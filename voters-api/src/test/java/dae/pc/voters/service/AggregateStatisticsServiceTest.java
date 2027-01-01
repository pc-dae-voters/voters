package dae.pc.voters.service;

import dae.pc.voters.config.SimClock;
import dae.pc.voters.dto.ChangesDto;
import dae.pc.voters.metrics.VotersMetrics;
import dae.pc.voters.security.Access;
import dae.pc.voters.security.AccessControl;
import dae.pc.voters.security.Grants;
import dae.pc.voters.security.Operation;
import dae.pc.voters.security.VoterPrincipal;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AggregateStatisticsService's access checks and validation, which refuse a request before any count is run.
 */
class AggregateStatisticsServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2027, 1, 1);

    private final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
    private final AccessControl accessControl = mock(AccessControl.class);
    private final VotersMetrics metrics = mock(VotersMetrics.class);
    private AggregateStatisticsService service;

    @BeforeEach
    void setUp() {
        SimClock clock = mock(SimClock.class);
        when(clock.today()).thenReturn(TODAY);
        when(jdbc.getJdbcOperations()).thenReturn(mock(JdbcOperations.class));
        when(jdbc.queryForObject(anyString(), anyMap(), eq(Long.class))).thenReturn(1L);
        when(jdbc.queryForList(anyString(), anyMap(), eq(String.class))).thenReturn(List.of("England", "Scotland"));
        service = new AggregateStatisticsService(jdbc, accessControl, clock, metrics, ObservationRegistry.NOOP, "32MB");
        VoterPrincipal user = new VoterPrincipal(1, "user", null, Set.of(), Grants.NONE);
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(user, null));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void access(String resource, Access access) {
        when(accessControl.access(any(), eq(resource), eq(Operation.READ))).thenReturn(access);
    }

    @SuppressWarnings("unchecked")
    private void verifyNoCount() {
        verify(jdbc, never()).query(anyString(), any(SqlParameterSource.class), any(RowMapper.class));
    }

    @Test
    void aUserWhoCantReadAnyConstituencysCitizensIsRefused() {
        access("citizens", Access.NONE);
        assertThatThrownBy(() -> service.count(false, List.of(), null, StatisticsFilter.NONE))
                .isInstanceOf(AccessDeniedException.class);
        verify(metrics).accessDenied("citizens", Operation.READ);
        verifyNoCount();
    }

    @Test
    void aCitizenWhoCanOnlyReadTheirOwnRecordsIsRefused() {
        access("voters", Access.OWN);
        assertThatThrownBy(() -> service.count(true, List.of(), null, StatisticsFilter.NONE))
                .isInstanceOf(AccessDeniedException.class);
        verify(metrics).accessDenied("voters", Operation.READ);
        verifyNoCount();
    }

    @Test
    void aConstituencyTheUserCantReadIsRefusedNotCountedAsZero() {
        access("citizens", Access.only(Set.of(5)));
        StatisticsFilter filter = new StatisticsFilter(6, null, null, null, null, null, null);
        assertThatThrownBy(() -> service.count(false, List.of(), null, filter))
                .isInstanceOf(AccessDeniedException.class).hasMessageContaining("constituency 6");
        verifyNoCount();
    }

    @Test
    void aNationalUserWithAConstituencyExcludedIsRefusedItsNumbers() {
        access("citizens", Access.allExcept(Set.of(6)));
        StatisticsFilter filter = new StatisticsFilter(6, null, null, null, null, null, null);
        assertThatThrownBy(() -> service.count(false, List.of(), null, filter))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void groupingsThatCouldGiveTooManyRowsAreRefused() {
        assertThatThrownBy(() -> AggregateStatisticsService.checkGroups(
                List.of(StatisticsGroup.CONSTITUENCY, StatisticsGroup.AGE_BAND), StatisticsFilter.NONE))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("more than 2000");
        assertThatThrownBy(() -> AggregateStatisticsService.checkGroups(
                List.of(StatisticsGroup.CONSTITUENCY, StatisticsGroup.CITIZEN_STATUS), null))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void constituenciesCanBeGroupedBySexOrVoterStatusOrAnythingForOneConstituency() {
        AggregateStatisticsService.checkGroups(List.of(StatisticsGroup.CONSTITUENCY, StatisticsGroup.SEX), null);
        AggregateStatisticsService.checkGroups(List.of(StatisticsGroup.VOTER_STATUS, StatisticsGroup.CONSTITUENCY), null);
        AggregateStatisticsService.checkGroups(List.of(StatisticsGroup.CONSTITUENCY, StatisticsGroup.AGE_BAND),
                new StatisticsFilter(5, null, null, null, null, null, null));
        AggregateStatisticsService.checkGroups(List.of(StatisticsGroup.NATION, StatisticsGroup.AGE_BAND), null);
    }

    @Test
    void atMostTwoDifferentGroups() {
        assertThatThrownBy(() -> service.count(false, List.of(StatisticsGroup.NATION, StatisticsGroup.SEX,
                StatisticsGroup.AGE_BAND), null, StatisticsFilter.NONE)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.count(false, List.of(StatisticsGroup.SEX, StatisticsGroup.SEX), null,
                StatisticsFilter.NONE)).isInstanceOf(BadRequestException.class).hasMessageContaining("twice");
        verifyNoCount();
    }

    @Test
    void theFiltersAreChecked() {
        access("citizens", Access.ALL);
        for (StatisticsFilter filter : List.of(
                new StatisticsFilter(null, null, -1, null, null, null, null),
                new StatisticsFilter(null, null, null, 151, null, null, null),
                new StatisticsFilter(null, null, 70, 60, null, null, null),
                new StatisticsFilter(null, null, null, null, "X", null, null),
                new StatisticsFilter(null, "Atlantis", null, null, null, null, null))) {
            assertThatThrownBy(() -> service.count(false, List.of(), null, filter))
                    .as(filter.toString()).isInstanceOf(BadRequestException.class);
        }
        verifyNoCount();
    }

    @Test
    void theFiltersAreNormalised() {
        StatisticsFilter checked = service.checkFilter(new StatisticsFilter(null, "scotland", 18, 18, " f ", null, null));
        assertThat(checked.nation()).isEqualTo("Scotland");
        assertThat(checked.sex()).isEqualTo("F");
    }

    @Test
    void aConstituencyThatDoesntExistIsABadRequest() {
        when(jdbc.queryForObject(anyString(), anyMap(), eq(Long.class))).thenReturn(0L);
        assertThatThrownBy(() -> service.checkFilter(new StatisticsFilter(999, null, null, null, null, null, null)))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("999");
    }

    @Test
    void countsCantBeForTheFuture() {
        assertThatThrownBy(() -> service.count(false, List.of(), TODAY.plusDays(1), StatisticsFilter.NONE))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("asOf");
    }

    @Test
    void changesNeedAValidPeriodGroupAndLimit() {
        access("citizens", Access.ALL);
        access("voters", Access.ALL);
        assertThatThrownBy(() -> service.changes(null, null, null, null, null, null, null))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("from");
        assertThatThrownBy(() -> service.changes(TODAY.plusDays(1), TODAY, null, null, null, null, null))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.changes(TODAY, null, StatisticsGroup.AGE_BAND, null, null, null, null))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.changes(TODAY, null, null, null, null, null, 0))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.changes(TODAY, null, null, null, null, null, 2001))
                .isInstanceOf(BadRequestException.class);
        verifyNoCount();
    }

    @Test
    void changesNeedAccessToCitizensOrVoters() {
        access("citizens", Access.NONE);
        access("voters", Access.OWN);
        assertThatThrownBy(() -> service.changes(TODAY.minusMonths(3), null, null, null, null, null, null))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoCount();
    }

    @Test
    void changesForAConstituencyTheUserCantReadAreRefused() {
        access("citizens", Access.only(Set.of(5)));
        access("voters", Access.only(Set.of(5)));
        assertThatThrownBy(() -> service.changes(TODAY.minusMonths(3), null, null, 6, null, null, null))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoCount();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aQueryThatTimesOutIsAQueryTimeout() {
        access("citizens", Access.ALL);
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenThrow(new DataAccessResourceFailureException("cancelled",
                        new SQLException("canceling statement due to statement timeout", "57014")));
        assertThatThrownBy(() -> service.count(false, List.of(), null, StatisticsFilter.NONE))
                .isInstanceOf(QueryTimeoutException.class);
    }

    @Test
    void onlyTimeoutsAreTimeouts() {
        assertThat(AggregateStatisticsService.isTimeout(new QueryTimeoutException("slow"))).isTrue();
        assertThat(AggregateStatisticsService.isTimeout(new DataAccessResourceFailureException("x",
                new SQLException("syntax error", "42601")))).isFalse();
    }

    @Test
    void totalsAddUpTheRowsAndLeaveOutWhatTheUserCantRead() {
        List<ChangesDto.Row> rows = List.of(
                new ChangesDto.Row(Map.of("nation", "England"), new ChangesDto.Counts(1L, 2L, null, null, null, null, null, null)),
                new ChangesDto.Row(Map.of("nation", "Wales"), new ChangesDto.Counts(3L, 4L, null, null, null, null, null, null)));
        ChangesDto.Counts totals = AggregateStatisticsService.totals(rows, true, false);
        assertThat(totals).isEqualTo(new ChangesDto.Counts(4L, 6L, null, null, null, null, null, null));
    }

    @Test
    void workMemMustBeASize() {
        assertThatThrownBy(() -> new AggregateStatisticsService(jdbc, accessControl, mock(SimClock.class), metrics,
                ObservationRegistry.NOOP, "1GB'; DROP TABLE citizen; --"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
