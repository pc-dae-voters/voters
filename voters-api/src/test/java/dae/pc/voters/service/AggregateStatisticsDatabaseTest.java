package dae.pc.voters.service;

import dae.pc.voters.config.SimClock;
import dae.pc.voters.dto.AggregateDto;
import dae.pc.voters.dto.ChangesDto;
import dae.pc.voters.metrics.VotersMetrics;
import dae.pc.voters.security.Access;
import dae.pc.voters.security.AccessControl;
import dae.pc.voters.security.Grants;
import dae.pc.voters.security.Operation;
import dae.pc.voters.security.VoterPrincipal;
import io.micrometer.observation.ObservationRegistry;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The aggregate statistics' SQL on a real PostgreSQL, with the schema bin/create-tables.sh creates from db/*.sql, and
 * the voter_events trigger in db/extras.sql. A few citizens, whose counts are worked out by hand in the comments:
 * <pre>
 * id  sex born        constituency               registered             notes
 * 1   M   1950-01-01  Alpha (1), England         2000-01-01, open
 * 2   F   1990-06-01  Beta (2), England          2010-01-01, edited
 * 3   F   1955-03-01  Gamma (3), Scotland, by    2000-01-01, open       registration removed 2026-12-15
 *                     the address's postcode
 * 4   M   2015-05-01  Beta, mother 2's           no                     child of 2 and 1
 * 5   F   1940-01-01  Alpha                      2000-01-01, open       died 2020-05-01
 * 6   M   2000-01-01  none                       no                     no parents
 * 7   F   1980-01-01  Beta, then Alpha           2026-06-01, open       moved 2026-11-01, status F
 * 8   M   2026-09-01  Alpha, mother 7's          no                     born in the period
 * 9   F   1960-01-01  none, Beta until removed   2005-01-01, edited     registration removed 2025-06-01
 * 10  M   1945-01-01  Alpha until removed        2000-01-01, open       died 2024-03-01, removed that day
 * 11  F   1946-01-01  Alpha until removed, then  2000-01-01, open       removed 2024-02-01, died 2024-04-01
 *                     none
 * </pre>
 */
class AggregateStatisticsDatabaseTest {

    private static final LocalDate TODAY = LocalDate.of(2027, 1, 1);

    private static EmbeddedPostgres postgres;
    private static DataSource dataSource;

    private final AccessControl accessControl = mock(AccessControl.class);
    private AggregateStatisticsService service;

    @BeforeAll
    static void createDatabase() throws Exception {
        postgres = EmbeddedPostgres.builder().start();
        dataSource = postgres.getPostgresDatabase();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        Path db = Path.of("..", "db");
        for (String file : sqlFiles()) {
            jdbc.execute(Files.readString(db.resolve(file)));
        }
        jdbc.execute("""
                UPDATE sim_clock SET anchor_sim = '2026-06-01 12:00', paused = TRUE;
                INSERT INTO constituencies (id, code, name, nation) VALUES
                    (1, 'E1', 'Alpha', 'England'), (2, 'E2', 'Beta', 'England'), (3, 'S1', 'Gamma', 'Scotland');
                INSERT INTO "con-postcodes" (postcode, con_code) VALUES ('G1 1AA', 'S1');
                INSERT INTO addresses (id, address, postcode, constituency_id) VALUES
                    (10, '1 Alpha Road', 'A1 1AA', 1), (20, '2 Beta Road', 'B1 1AA', 2), (30, '3 Gamma Road', 'G1 1AA', NULL);
                INSERT INTO citizen (id, status_id, gender, died) VALUES
                    (1, 2, 'M', NULL), (2, 2, 'F', NULL), (3, 2, 'F', NULL), (4, 2, 'M', NULL),
                    (5, 2, 'F', '2020-05-01'), (6, 2, 'M', NULL), (7, 4, 'F', NULL), (8, 2, 'M', NULL),
                    (9, 2, 'F', NULL), (10, 2, 'M', '2024-03-01'), (11, 2, 'F', '2024-04-01');
                INSERT INTO births (citizen_id, date, gender, mother_id, father_id) VALUES
                    (1, '1950-01-01', 'M', NULL, NULL), (2, '1990-06-01', 'F', NULL, NULL),
                    (3, '1955-03-01', 'F', NULL, NULL), (4, '2015-05-01', 'M', 2, 1),
                    (5, '1940-01-01', 'F', NULL, NULL), (6, '2000-01-01', 'M', NULL, NULL),
                    (7, '1980-01-01', 'F', NULL, NULL), (8, '2026-09-01', 'M', 7, NULL),
                    (9, '1960-01-01', 'F', NULL, NULL), (10, '1945-01-01', 'M', NULL, NULL),
                    (11, '1946-01-01', 'F', NULL, NULL);
                INSERT INTO voters (citizen_id, address_id, open_register, registration_date) VALUES
                    (1, 10, TRUE, '2000-01-01'), (2, 20, FALSE, '2010-01-01'), (3, 30, TRUE, '2000-01-01'),
                    (5, 10, TRUE, '2000-01-01'), (7, 20, TRUE, '2026-06-01');
                -- The simulator's move, which sets the registration date to the day of the move
                UPDATE voters SET address_id = 10, registration_date = '2026-11-01' WHERE citizen_id = 7;
                -- 9 registered in 2005 and removed in 2025, so she is only counted as a voter before then
                INSERT INTO voters (citizen_id, address_id, open_register, registration_date) VALUES
                    (9, 20, FALSE, '2005-01-01'), (10, 10, TRUE, '2000-01-01'), (11, 10, TRUE, '2000-01-01');
                -- 11 is removed before she dies, 10 on the day he dies
                UPDATE sim_clock SET anchor_sim = '2024-02-01 12:00';
                DELETE FROM voters WHERE citizen_id = 11;
                UPDATE sim_clock SET anchor_sim = '2024-03-01 12:00';
                DELETE FROM voters WHERE citizen_id = 10;
                UPDATE sim_clock SET anchor_sim = '2025-06-01 12:00';
                DELETE FROM voters WHERE citizen_id = 9;
                -- A change that isn't a move isn't recorded
                UPDATE voters SET open_register = TRUE WHERE citizen_id = 2;
                UPDATE voters SET open_register = FALSE WHERE citizen_id = 2;
                UPDATE sim_clock SET anchor_sim = '2026-12-15 12:00';
                DELETE FROM voters WHERE citizen_id = 3;
                UPDATE sim_clock SET anchor_sim = '2027-01-01 12:00';
                -- 3 is registered again, so the counts on the 1st of January include her
                INSERT INTO voters (citizen_id, address_id, open_register, registration_date) VALUES
                    (3, 30, TRUE, '2000-01-01');
                """);
    }

    // The SQL files in the order bin/create-tables.sh runs them, so the test's schema is the one it creates
    private static List<String> sqlFiles() throws IOException {
        String script = Files.readString(Path.of("..", "bin", "create-tables.sh"));
        Matcher all = Pattern.compile("# Use all tables in dependency order\\s+SQL_FILES=\\(([^)]*)\\)").matcher(script);
        assertThat(all.find()).as("bin/create-tables.sh's list of SQL files").isTrue();
        List<String> files = new ArrayList<>();
        Matcher file = Pattern.compile("\"([\\w-]+\\.sql)\"").matcher(all.group(1));
        while (file.find()) {
            files.add(file.group(1));
        }
        assertThat(files).contains("voter-events.sql", "extras.sql");
        return files;
    }

    @AfterAll
    static void stopDatabase() throws IOException {
        if (postgres != null) {
            postgres.close();
        }
    }

    @BeforeEach
    void setUp() {
        SimClock clock = mock(SimClock.class);
        when(clock.today()).thenReturn(TODAY);
        service = new AggregateStatisticsService(new NamedParameterJdbcTemplate(dataSource), accessControl, clock,
                mock(VotersMetrics.class), ObservationRegistry.NOOP, "32MB");
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(
                new VoterPrincipal(1, "user", null, Set.of(), Grants.NONE), null));
        access(Access.ALL);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void access(Access access) {
        when(accessControl.access(any(), eq("citizens"), eq(Operation.READ))).thenReturn(access);
        when(accessControl.access(any(), eq("voters"), eq(Operation.READ))).thenReturn(access);
    }

    private static Map<Object, Long> byGroup(AggregateDto dto, String key) {
        Map<Object, Long> counts = new java.util.LinkedHashMap<>();
        dto.rows().forEach(r -> counts.put(r.group().get(key), r.count()));
        return counts;
    }

    @Test
    void theTriggerRecordsRegistrationsMovesAndRemovals() {
        List<Map<String, Object>> events = new JdbcTemplate(dataSource).queryForList("""
                SELECT citizen_id, event, event_date::text AS date, from_constituency_id, to_constituency_id
                FROM voter_events WHERE citizen_id IN (3, 7) ORDER BY id""");
        assertThat(events).extracting(e -> e.get("citizen_id") + " " + e.get("event") + " " + e.get("date") + " "
                + e.get("from_constituency_id") + " " + e.get("to_constituency_id")).containsExactly(
                "3 REGISTERED 2000-01-01 null 3",
                "7 REGISTERED 2026-06-01 null 2",
                "7 MOVED 2026-11-01 2 1",
                "3 REMOVED 2026-12-15 3 null",
                "3 REGISTERED 2000-01-01 null 3");
        assertThat(new JdbcTemplate(dataSource).queryForObject(
                "SELECT count(*) FROM voter_events WHERE citizen_id = 2", Long.class)).isEqualTo(1);
    }

    @Test
    void citizensAliveByConstituency() {
        AggregateDto dto = service.count(false, List.of(StatisticsGroup.CONSTITUENCY), null, StatisticsFilter.NONE);
        // 5 has died, 6 is in no constituency, nor is 9, who isn't registered now, 4 is in his mother's, 8 in his
        // mother's since she moved
        assertThat(byGroup(dto, "constituencyId")).containsExactly(Map.entry(1, 3L), Map.entry(2, 2L),
                Map.entry(3, 1L), new java.util.AbstractMap.SimpleEntry<>(null, 2L));
        assertThat(dto.rows().getFirst().group()).containsEntry("constituency", "Alpha");
        assertThat(dto.total()).isEqualTo(8);
        assertThat(dto.asOf()).isEqualTo(TODAY);
    }

    @Test
    void registeredVotersOver65InScotland() {
        AggregateDto dto = service.count(true, List.of(), null,
                new StatisticsFilter(null, "scotland", 65, null, null, null, null));
        assertThat(dto.total()).isEqualTo(1);
        assertThat(dto.filters()).containsEntry("nation", "Scotland").containsEntry("minAge", 65);
    }

    @Test
    void votersByNationAndAgeBand() {
        AggregateDto dto = service.count(true, List.of(StatisticsGroup.NATION, StatisticsGroup.AGE_BAND), null,
                StatisticsFilter.NONE);
        assertThat(dto.rows()).extracting(r -> r.group().get("nation") + " " + r.group().get("ageBand") + " " + r.count())
                .containsExactly("England 35-44 1", "England 45-54 1", "England 75-84 1", "Scotland 65-74 1");
    }

    @Test
    void citizensByVoterStatusAndSex() {
        AggregateDto dto = service.count(false, List.of(StatisticsGroup.VOTER_STATUS, StatisticsGroup.SEX), null,
                StatisticsFilter.NONE);
        assertThat(dto.rows()).extracting(r -> r.group().get("voterStatus") + " " + r.group().get("sex") + " " + r.count())
                .containsExactly("EDITED_REGISTER F 1", "NOT_REGISTERED F 1", "NOT_REGISTERED M 3", "OPEN_REGISTER F 2",
                        "OPEN_REGISTER M 1");
    }

    @Test
    void countsOnAPastDate() {
        // On 1 January 2020 5 was alive, 4 was born, 9, 10 and 11 were registered, 7 and 8 weren't registered or
        // born, and 7's first registration, before her move, was later
        AggregateDto dto = service.count(true, List.of(), LocalDate.of(2020, 1, 1), StatisticsFilter.NONE);
        assertThat(dto.total()).isEqualTo(7);
        AggregateDto citizens = service.count(false, List.of(StatisticsGroup.AGE_BAND), LocalDate.of(2020, 1, 1),
                new StatisticsFilter(null, null, null, 17, null, null, null));
        assertThat(byGroup(citizens, "ageBand")).containsExactly(Map.entry("0-17", 1L));
    }

    @Test
    void aVoterRemovedSinceIsCountedOnAPastDateWhereTheyWereRemovedFrom() {
        // 9 was registered in Beta until her removal on 1 June 2025, when 1, 2 and 3 were registered too, and, in
        // 2020, 10 and 11 in Alpha
        AggregateDto before = service.count(true, List.of(StatisticsGroup.CONSTITUENCY), LocalDate.of(2020, 1, 1),
                StatisticsFilter.NONE);
        assertThat(byGroup(before, "constituencyId")).containsExactly(Map.entry(1, 4L), Map.entry(2, 2L),
                Map.entry(3, 1L));
        assertThat(service.count(true, List.of(), LocalDate.of(2025, 5, 31), StatisticsFilter.NONE).total())
                .isEqualTo(4);
        // Removed on the day
        assertThat(service.count(true, List.of(), LocalDate.of(2025, 6, 1), StatisticsFilter.NONE).total())
                .isEqualTo(3);
        // The register doesn't keep whether a removed voter was on the open register, so she is on the edited one
        AggregateDto status = service.count(false, List.of(StatisticsGroup.VOTER_STATUS), LocalDate.of(2020, 1, 1),
                new StatisticsFilter(2, null, null, null, "F", null, null));
        assertThat(byGroup(status, "voterStatus")).containsExactly(Map.entry("EDITED_REGISTER", 2L));
        // Not registered now, so in no constituency, as she has no parents
        AggregateDto now = service.count(false, List.of(StatisticsGroup.VOTER_STATUS), null,
                new StatisticsFilter(null, null, 60, 70, "F", null, null));
        assertThat(byGroup(now, "voterStatus")).containsExactly(Map.entry("NOT_REGISTERED", 1L));
    }

    @Test
    void aConstituencyOfficerCountsTheVotersRemovedFromTheirConstituencySinceAPastDate() {
        access(Access.only(Set.of(2)));
        // 2 and 9, found by their removal's constituency
        assertThat(service.count(true, List.of(), LocalDate.of(2020, 1, 1), StatisticsFilter.NONE).total())
                .isEqualTo(2);
        assertThat(service.count(true, List.of(), null, StatisticsFilter.NONE).total()).isEqualTo(1);
    }

    @Test
    void aRegistrationMadeAgainWithAnEarlierDateCountsFromThatDate() {
        // 3 was removed on 15 December 2026 and registered again on 1 January 2027 with her first registration's
        // date, so she is counted in between, see docs/spec/aggregates.md's Past dates
        AggregateDto dto = service.count(true, List.of(), LocalDate.of(2026, 12, 20),
                new StatisticsFilter(3, null, null, null, null, null, null));
        assertThat(dto.total()).isEqualTo(1);
    }

    @Test
    void citizenStatusAndVoterStatusFilters() {
        assertThat(service.count(false, List.of(), null,
                new StatisticsFilter(null, null, null, null, null, "f", null)).total()).isEqualTo(1);
        assertThat(service.count(false, List.of(), null,
                new StatisticsFilter(null, null, null, null, "M", null, VoterStatus.NOT_REGISTERED)).total()).isEqualTo(3);
    }

    @Test
    void aConstituencyOfficerOnlyCountsTheirConstituency() {
        access(Access.only(Set.of(2)));
        AggregateDto dto = service.count(false, List.of(StatisticsGroup.CONSTITUENCY), null, StatisticsFilter.NONE);
        // 2 and her son 4, not 6, who is in no constituency, or 7, who moved out
        assertThat(byGroup(dto, "constituencyId")).containsExactly(Map.entry(2, 2L));
        assertThatThrownBy(() -> service.count(false, List.of(), null,
                new StatisticsFilter(1, null, null, null, null, null, null))).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void nationalAccessWithAnExclusionCountsTheRestAndThoseInNoConstituency() {
        access(Access.allExcept(Set.of(1)));
        AggregateDto dto = service.count(false, List.of(StatisticsGroup.CONSTITUENCY), null, StatisticsFilter.NONE);
        assertThat(byGroup(dto, "constituencyId")).containsOnlyKeys(2, 3, null);
        assertThat(dto.total()).isEqualTo(5);
    }

    @Test
    void ownAccessIsRefused() {
        access(Access.OWN);
        assertThatThrownBy(() -> service.count(false, List.of(), null, StatisticsFilter.NONE))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.changes(LocalDate.of(2026, 1, 1), null, null, null, null, null, null))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void changesByConstituency() {
        ChangesDto dto = service.changes(LocalDate.of(2026, 1, 1), null, null, null, null, null, null);
        Map<Object, ChangesDto.Counts> rows = new java.util.HashMap<>();
        dto.rows().forEach(r -> rows.put(r.group().get("constituencyId"), r.changes()));
        // Alpha: 8 born, 7 moved in; Beta: 7 registered, then moved out; Gamma: 3 removed
        assertThat(rows.get(1)).isEqualTo(new ChangesDto.Counts(1L, 0L, 0L, 1L, 0L, 0L, 0L, 1L));
        assertThat(rows.get(2)).isEqualTo(new ChangesDto.Counts(0L, 0L, 1L, 0L, 1L, 0L, 0L, 0L));
        assertThat(rows.get(3)).isEqualTo(new ChangesDto.Counts(0L, 0L, 0L, 0L, 0L, 1L, 0L, -1L));
        assertThat(dto.totals()).isEqualTo(new ChangesDto.Counts(1L, 0L, 1L, 1L, 1L, 1L, 0L, 0L));
        assertThat(dto.to()).isEqualTo(TODAY);
    }

    @Test
    void changesSortedByTheLargestFall() {
        ChangesDto dto = service.changes(LocalDate.of(2026, 1, 1), null, null, null, null,
                ChangesSort.NET_VOTER_CHANGE_ASC, 1);
        assertThat(dto.rows()).singleElement().satisfies(r -> assertThat(r.group()).containsEntry("constituency", "Gamma"));
    }

    @Test
    void deathsAndVoterDeaths() {
        ChangesDto dto = service.changes(LocalDate.of(2020, 1, 1), LocalDate.of(2020, 12, 31), StatisticsGroup.NATION,
                null, null, null, null);
        assertThat(dto.rows()).singleElement().satisfies(r -> {
            assertThat(r.group()).containsEntry("nation", "England");
            assertThat(r.changes().deaths()).isEqualTo(1);
            assertThat(r.changes().voterDeaths()).isEqualTo(1);
            assertThat(r.changes().netVoterChange()).isEqualTo(-1);
        });
    }

    private Map<Object, ChangesDto.Counts> changes(LocalDate from, LocalDate to) {
        Map<Object, ChangesDto.Counts> rows = new java.util.HashMap<>();
        service.changes(from, to, null, null, null, null, null).rows()
                .forEach(r -> rows.put(r.group().get("constituencyId"), r.changes()));
        return rows;
    }

    @Test
    void aVoterWhoDiesAndIsRemovedIsCountedOnceInTheNetChange() {
        // 10 was registered the day before he died, so he is a voter's death, and his removal that day isn't
        // subtracted again. 11 was removed before she died, so her death isn't a voter's, and she is in no
        // constituency when she dies
        Map<Object, ChangesDto.Counts> year = changes(LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31));
        assertThat(year.get(1)).isEqualTo(new ChangesDto.Counts(0L, 1L, 0L, 0L, 0L, 2L, 1L, -2L));
        assertThat(year.get(null)).isEqualTo(new ChangesDto.Counts(0L, 1L, 0L, 0L, 0L, 0L, 0L, 0L));
        // Period by period, each voter is subtracted once
        assertThat(changes(LocalDate.of(2024, 2, 1), LocalDate.of(2024, 2, 29)).get(1))
                .isEqualTo(new ChangesDto.Counts(0L, 0L, 0L, 0L, 0L, 1L, 0L, -1L));
        assertThat(changes(LocalDate.of(2024, 3, 1), LocalDate.of(2024, 3, 1)).get(1))
                .isEqualTo(new ChangesDto.Counts(0L, 1L, 0L, 0L, 0L, 1L, 1L, -1L));
        assertThat(changes(LocalDate.of(2024, 4, 1), LocalDate.of(2024, 4, 1)).get(null))
                .isEqualTo(new ChangesDto.Counts(0L, 1L, 0L, 0L, 0L, 0L, 0L, 0L));
    }

    @Test
    void movesWithinANationArentMovesBetweenNations() {
        ChangesDto dto = service.changes(LocalDate.of(2026, 1, 1), null, StatisticsGroup.NATION, null, null, null, null);
        assertThat(dto.rows()).allSatisfy(r -> {
            assertThat(r.changes().movesIn()).isZero();
            assertThat(r.changes().movesOut()).isZero();
        });
    }

    @Test
    void changesWithoutVoterAccessOnlyHaveBirthsAndDeaths() {
        when(accessControl.access(any(), eq("citizens"), eq(Operation.READ))).thenReturn(Access.only(Set.of(1)));
        when(accessControl.access(any(), eq("voters"), eq(Operation.READ))).thenReturn(Access.NONE);
        ChangesDto dto = service.changes(LocalDate.of(2026, 1, 1), null, null, null, null, null, null);
        assertThat(dto.rows()).singleElement().satisfies(r -> {
            assertThat(r.group()).containsEntry("constituencyId", 1);
            assertThat(r.changes()).isEqualTo(new ChangesDto.Counts(1L, 0L, null, null, null, null, null, null));
        });
    }
}
