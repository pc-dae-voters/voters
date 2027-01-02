package dae.pc.voters.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The aggregate statistics' SQL: the groups and filters pick fixed fragments, and every value is a bind parameter.
 * AggregateStatisticsDatabaseTest runs it on a database.
 */
@SuppressWarnings("unchecked")
class AggregateQueriesTest {

    private final MapSqlParameterSource params = new MapSqlParameterSource();

    @Test
    void aTotalHasNoGroupBy() {
        String sql = AggregateQueries.count(false, List.of(), StatisticsFilter.NONE, "TRUE", null, params);
        assertThat(sql).contains("count(*) AS n").doesNotContain("GROUP BY").doesNotContain(":narrow")
                .doesNotContain("p.registered\n").endsWith("LIMIT :limit");
    }

    @Test
    void groupsAddTheirColumnsAndAreGroupedByPosition() {
        String sql = AggregateQueries.count(false, List.of(StatisticsGroup.CONSTITUENCY, StatisticsGroup.AGE_BAND),
                StatisticsFilter.NONE, "TRUE", null, params);
        assertThat(sql).contains("p.constituency_id AS \"constituencyId\"", "k.name AS \"constituency\"",
                "AS \"ageBand\"", "'65-74'", "'85+'", "GROUP BY 1, 2, 3",
                // Constituencies by name
                "ORDER BY 2 NULLS LAST, 1 NULLS LAST, 3 NULLS LAST");
    }

    @Test
    void votersAreTheRegisteredCitizens() {
        String sql = AggregateQueries.count(true, List.of(StatisticsGroup.VOTER_STATUS), StatisticsFilter.NONE,
                "TRUE", null, params);
        assertThat(sql).contains("WHERE (v.id IS NOT NULL OR r.citizen_id IS NOT NULL)", "AND p.registered", "AS \"voterStatus\"");
    }

    @Test
    void theAccessConditionIsApplied() {
        String sql = AggregateQueries.count(false, List.of(), StatisticsFilter.NONE, "p.constituency_id IN (:access)",
                List.of(5), params);
        assertThat(sql).contains("AND p.constituency_id IN (:access)", "constituency_id IN (:narrow)");
        assertThat((List<Object>) params.getValue("narrow")).containsExactly(5);
    }

    @Test
    void narrowingToNoConstituencyMatchesNothing() {
        AggregateQueries.count(false, List.of(), StatisticsFilter.NONE, "TRUE", List.of(), params);
        assertThat((List<Object>) params.getValue("narrow")).containsExactly(-1);
    }

    @Test
    void filtersAreBindParameters() {
        StatisticsFilter filter = new StatisticsFilter(12, "Scotland'; DROP TABLE citizen; --", 65, 80, "F",
                "B", VoterStatus.OPEN_REGISTER);
        String sql = AggregateQueries.count(false, List.of(), filter, "TRUE", null, params);
        assertThat(sql).contains("p.constituency_id = :constituencyId", "lower(k.nation) = lower(:nation)",
                ">= :minAge", "<= :maxAge", "p.gender = :sex", "lower(cs.code) = lower(:citizenStatus)",
                "= :voterStatus").doesNotContain("DROP TABLE").doesNotContain("Scotland");
        assertThat(params.getValue("nation")).isEqualTo("Scotland'; DROP TABLE citizen; --");
        assertThat(params.getValue("voterStatus")).isEqualTo("OPEN_REGISTER");
        assertThat(params.getValue("minAge")).isEqualTo(65);
    }

    @Test
    void changesCountEachMeasureWithItsAccess() {
        String sql = AggregateQueries.changes(StatisticsGroup.CONSTITUENCY, StatisticsFilter.NONE,
                column -> column + " IN (:citizenAccess)", column -> column + " IN (:voterAccess)", params);
        assertThat(sql).contains("'births'", "'deaths'", "'voterDeaths'", "'registrations'", "'movesIn'",
                "'movesOut'", "'removals'", "e.to_constituency_id IN (:voterAccess)",
                "e.from_constituency_id IN (:voterAccess)", "constituency_id IN (:citizenAccess)",
                "e.from_constituency_id IS DISTINCT FROM e.to_constituency_id", "GROUP BY 1, 2");
    }

    @Test
    void changesWithoutVoterAccessOnlyCountBirthsAndDeaths() {
        String sql = AggregateQueries.changes(StatisticsGroup.NATION, StatisticsFilter.NONE,
                column -> "TRUE", null, params);
        assertThat(sql).contains("'births'", "'deaths'", "k.nation AS \"nation\"")
                .doesNotContain("SELECT e.to_constituency_id").doesNotContain("SELECT e.from_constituency_id");
    }

    @Test
    void movesBetweenNationsCrossWhenTheNationsDiffer() {
        String sql = AggregateQueries.changes(StatisticsGroup.NATION, StatisticsFilter.NONE, null, column -> "TRUE", params);
        assertThat(sql).contains("kf.nation IS DISTINCT FROM kt.nation").doesNotContain("'births' AS measure");
    }

    @Test
    void changesAreOnlyByConstituencyOrNation() {
        assertThatThrownBy(() -> AggregateQueries.changes(StatisticsGroup.SEX, StatisticsFilter.NONE,
                c -> "TRUE", c -> "TRUE", params)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AggregateQueries.changes(StatisticsGroup.NATION, StatisticsFilter.NONE,
                null, null, params)).isInstanceOf(IllegalArgumentException.class);
    }
}
