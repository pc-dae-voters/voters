package dae.pc.voters.service;

import dae.pc.voters.config.SimClock;
import dae.pc.voters.dto.AggregateDto;
import dae.pc.voters.dto.ChangesDto;
import dae.pc.voters.metrics.VotersMetrics;
import dae.pc.voters.security.Access;
import dae.pc.voters.security.AccessControl;
import dae.pc.voters.security.AccessSql;
import dae.pc.voters.security.Operation;
import dae.pc.voters.security.VoterPrincipal;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Supplier;

/**
 * Aggregate counts of citizens and registered voters, and the changes between two dates, for questions like "how many
 * registered voters over 65 are there in Scotland?" without listing citizens, see docs/spec/aggregates.md. They only
 * count the records in the constituencies the signed in user can read, the same access as listing citizens or voters,
 * see AccessControl, applied in SQL by security.AccessSql: a constituency's officer gets their constituency's numbers,
 * a national role everything, and a user who can't read any constituency's records gets 403 Forbidden, never a number.
 * <p>
 * The groupings and filters are enums and typed values, never SQL. A grouping that could give more than MAX_GROUPS rows
 * is refused before it runs, and the queries time out after voters.statistics.timeout. Each query is observed as
 * voters.statistics, tagged with the query's kind only, which gives the voters_statistics_seconds metric and, when
 * tracing is on, a span.
 */
@Service
@Transactional(readOnly = true)
public class AggregateStatisticsService {

    /** The most rows a count or changes can return. */
    public static final int MAX_GROUPS = 2000;

    /** The most groups a count can be grouped by. */
    public static final int MAX_GROUP_BY = 2;

    /** The oldest age a filter can give. */
    public static final int MAX_AGE = 150;

    private final NamedParameterJdbcTemplate jdbc;
    private final AccessControl accessControl;
    private final SimClock clock;
    private final VotersMetrics metrics;
    private final ObservationRegistry observations;
    private final String workMem;

    @Autowired
    public AggregateStatisticsService(DataSource dataSource, AccessControl accessControl, SimClock clock,
                                      VotersMetrics metrics, ObservationRegistry observations,
                                      @Value("${voters.statistics.timeout:PT30S}") Duration timeout,
                                      @Value("${voters.statistics.work-mem:32MB}") String workMem) {
        this(new NamedParameterJdbcTemplate(timed(dataSource, timeout)), accessControl, clock, metrics, observations,
                workMem);
    }

    AggregateStatisticsService(NamedParameterJdbcTemplate jdbc, AccessControl accessControl, SimClock clock,
                               VotersMetrics metrics, ObservationRegistry observations, String workMem) {
        if (!workMem.matches("\\d{1,6}(kB|MB)")) {
            throw new IllegalArgumentException("voters.statistics.work-mem must be a number of kB or MB, e.g. 32MB");
        }
        this.jdbc = jdbc;
        this.accessControl = accessControl;
        this.clock = clock;
        this.metrics = metrics;
        this.observations = observations;
        this.workMem = workMem;
    }

    // A JdbcTemplate whose statements are cancelled after the timeout
    private static JdbcTemplate timed(DataSource dataSource, Duration timeout) {
        JdbcTemplate template = new JdbcTemplate(dataSource);
        template.setQueryTimeout((int) Math.max(1, timeout.toSeconds()));
        return template;
    }

    /**
     * Counts the citizens, or if voters, the citizens registered to vote, alive on asOf, the virtual date by default.
     */
    public AggregateDto count(boolean voters, List<StatisticsGroup> groupBy, LocalDate asOf,
                              StatisticsFilter filter) {
        VoterPrincipal user = AccessControl.requireUser();
        String resource = voters ? "voters" : "citizens";
        LocalDate today = clock.today();
        LocalDate date = asOf != null ? asOf : today;
        if (date.isAfter(today)) {
            throw new BadRequestException("asOf can't be after the simulation's date, " + today);
        }
        List<StatisticsGroup> groups = groupBy != null ? List.copyOf(groupBy) : List.of();
        checkGroups(groups, filter);
        StatisticsFilter checked = checkFilter(filter);

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("asOf", Date.valueOf(date))
                .addValue("limit", MAX_GROUPS + 1);
        Access readable = readAccess(user, resource);
        String access = AccessSql.condition(readable, "p.constituency_id", "access", params);
        if (access == null) {
            throw denied(resource);
        }
        requireConstituency(readable, checked, resource);
        List<Integer> narrow = narrow(readable, checked);
        String sql = AggregateQueries.count(voters, groups, checked, access, narrow, params);
        List<AggregateDto.Row> rows = observe(resource, () -> jdbc.query(sql, params, (rs, i) -> {
            Map<String, Object> group = new LinkedHashMap<>();
            for (StatisticsGroup g : groups) {
                group.put(g.key(), value(rs, g.key()));
                if (g == StatisticsGroup.CONSTITUENCY) {
                    group.put("constituency", rs.getString("constituency"));
                }
            }
            return new AggregateDto.Row(group, rs.getLong("n"));
        }));
        if (rows.size() > MAX_GROUPS) {
            throw new BadRequestException("The grouping gives more than " + MAX_GROUPS + " rows, add a filter or group by less");
        }
        // A total over no groups is one row, with a count of 0 when nothing matches
        long total = rows.stream().mapToLong(AggregateDto.Row::count).sum();
        return new AggregateDto(resource, date, groups, filters(checked), total, rows);
    }

    /**
     * The births, deaths, voter registrations and moves between from and to, inclusive, by constituency or nation.
     *
     * @param to    the virtual date by default
     * @param limit the most rows to return, after sorting, all by default
     */
    public ChangesDto changes(LocalDate from, LocalDate to, StatisticsGroup groupBy, Integer constituencyId,
                              String nation, ChangesSort sort, Integer limit) {
        VoterPrincipal user = AccessControl.requireUser();
        if (from == null) {
            throw new BadRequestException("from is required");
        }
        LocalDate end = to != null ? to : clock.today();
        if (from.isAfter(end)) {
            throw new BadRequestException("from, " + from + ", is after to, " + end);
        }
        StatisticsGroup group = groupBy != null ? groupBy : StatisticsGroup.CONSTITUENCY;
        if (group != StatisticsGroup.CONSTITUENCY && group != StatisticsGroup.NATION) {
            throw new BadRequestException("Changes can only be grouped by CONSTITUENCY or NATION");
        }
        if (limit != null && (limit < 1 || limit > MAX_GROUPS)) {
            throw new BadRequestException("limit must be between 1 and " + MAX_GROUPS);
        }
        StatisticsFilter filter = checkFilter(new StatisticsFilter(constituencyId, nation, null, null,
                null, null, null));

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("from", Date.valueOf(from))
                .addValue("to", Date.valueOf(end))
                .addValue("asOf", Date.valueOf(end))
                .addValue("limit", MAX_GROUPS + 1);
        Access citizens = accessControl.access(user, "citizens", Operation.READ);
        Access voters = accessControl.access(user, "voters", Operation.READ);
        if (constituencyId != null && !citizens.allows(constituencyId) && !voters.allows(constituencyId)) {
            throw denied("citizens", constituencyId);
        }
        AggregateQueries.AccessCondition citizenAccess = condition(citizens, "citizenAccess", params);
        AggregateQueries.AccessCondition voterAccess = condition(voters, "voterAccess", params);
        if (citizenAccess == null && voterAccess == null) {
            throw denied("citizens");
        }
        String sql = AggregateQueries.changes(group, filter, citizenAccess, voterAccess, params);
        List<ChangesDto.Row> rows = new ArrayList<>(observe("changes", () -> jdbc.query(sql, params, (rs, i) -> {
            Map<String, Object> key = new LinkedHashMap<>();
            if (group == StatisticsGroup.CONSTITUENCY) {
                key.put("constituencyId", value(rs, "constituencyId"));
                key.put("constituency", rs.getString("constituency"));
            } else {
                key.put("nation", rs.getString("nation"));
            }
            return new ChangesDto.Row(key, counts(rs, citizenAccess != null, voterAccess != null));
        })));
        if (rows.size() > MAX_GROUPS) {
            throw new BadRequestException("The changes have more than " + MAX_GROUPS + " rows, add a filter");
        }
        ChangesDto.Counts totals = totals(rows, citizenAccess != null, voterAccess != null);
        Comparator<ChangesDto.Row> net = Comparator.comparing(r -> r.changes().netVoterChange(),
                Comparator.nullsLast(Comparator.naturalOrder()));
        switch (sort != null ? sort : ChangesSort.GROUP) {
            case NET_VOTER_CHANGE_ASC -> rows.sort(net);
            case NET_VOTER_CHANGE_DESC -> rows.sort(Comparator.comparing((ChangesDto.Row r) -> r.changes().netVoterChange(),
                    Comparator.nullsLast(Comparator.reverseOrder())));
            case GROUP -> {
                // The query's order
            }
        }
        List<ChangesDto.Row> limited = limit != null && rows.size() > limit ? rows.subList(0, limit) : rows;
        Map<String, Object> filters = filters(filter);
        if (sort != null) {
            filters.put("sort", sort);
        }
        if (limit != null) {
            filters.put("limit", limit);
        }
        return new ChangesDto(from, end, group, filters, totals, List.copyOf(limited));
    }

    private Access readAccess(VoterPrincipal user, String resource) {
        return accessControl.access(user, resource, Operation.READ);
    }

    private static AggregateQueries.AccessCondition condition(Access access, String param, MapSqlParameterSource params) {
        // Checked once, so a column's condition is only made if the access allows some constituency
        if (AccessSql.condition(access, "constituency_id", param, params) == null) {
            return null;
        }
        return column -> AccessSql.condition(access, column, param, params);
    }

    /**
     * The only constituencies the count can have rows for, to look their citizens up by index: the constituencyId
     * filter's, or the nation filter's, or the ones the user can read if they don't have national access, null if
     * it's every constituency.
     */
    private List<Integer> narrow(Access access, StatisticsFilter filter) {
        if (filter.constituencyId() != null) {
            return List.of(filter.constituencyId());
        }
        List<Integer> nation = filter.nation() != null
                ? jdbc.queryForList("SELECT id FROM constituencies WHERE nation = :nation",
                Map.of("nation", filter.nation()), Integer.class)
                : null;
        if (access.national()) {
            return nation != null ? nation.stream().filter(access::allows).toList() : null;
        }
        return access.constituencies().stream().filter(id -> nation == null || nation.contains(id)).sorted().toList();
    }

    /**
     * 403 Forbidden if the filter is on a constituency whose records the user can't read, rather than a count of 0.
     */
    private void requireConstituency(Access access, StatisticsFilter filter, String resource) {
        if (filter.constituencyId() != null && !access.allows(filter.constituencyId())) {
            throw denied(resource, filter.constituencyId());
        }
    }

    private AccessDeniedException denied(String resource, int constituencyId) {
        metrics.accessDenied(resource, Operation.READ);
        return new AccessDeniedException("You don't have access to read " + resource + " records in constituency "
                + constituencyId + ", so you can't see its statistics");
    }

    private AccessDeniedException denied(String resource) {
        metrics.accessDenied(resource, Operation.READ);
        return new AccessDeniedException("You don't have access to read " + resource
                + " records in any constituency, so you can't see their statistics");
    }

    /**
     * Refuses groupings that are repeated, too many, or could give more than MAX_GROUPS rows.
     */
    static void checkGroups(List<StatisticsGroup> groups, StatisticsFilter filter) {
        if (groups.size() > MAX_GROUP_BY) {
            throw new BadRequestException("Group by at most " + MAX_GROUP_BY + " of " + Arrays.toString(StatisticsGroup.values()));
        }
        if (new HashSet<>(groups).size() != groups.size()) {
            throw new BadRequestException("groupBy has the same group twice: " + groups);
        }
        long rows = 1;
        for (StatisticsGroup group : groups) {
            rows *= group == StatisticsGroup.CONSTITUENCY && filter != null && filter.constituencyId() != null
                    ? 1 : group.maxValues();
        }
        if (rows > MAX_GROUPS) {
            throw new BadRequestException("Grouping by " + groups + " could give " + rows + " rows, more than "
                    + MAX_GROUPS + ". Group constituencies by at most SEX or VOTER_STATUS as well, or filter on a "
                    + "constituencyId");
        }
    }

    /**
     * Checks the filter's values, a BadRequestException if one isn't valid, and returns it with the values normalised,
     * e.g. the nation's name as the constituencies table has it.
     */
    StatisticsFilter checkFilter(StatisticsFilter filter) {
        if (filter == null) {
            return StatisticsFilter.NONE;
        }
        Integer minAge = filter.minAge();
        Integer maxAge = filter.maxAge();
        for (Integer age : Arrays.asList(minAge, maxAge)) {
            if (age != null && (age < 0 || age > MAX_AGE)) {
                throw new BadRequestException("Ages must be between 0 and " + MAX_AGE);
            }
        }
        if (minAge != null && maxAge != null && minAge > maxAge) {
            throw new BadRequestException("minAge, " + minAge + ", is more than maxAge, " + maxAge);
        }
        String sex = filter.sex();
        if (sex != null) {
            sex = sex.trim().toUpperCase(Locale.ROOT);
            if (!sex.equals("M") && !sex.equals("F")) {
                throw new BadRequestException("sex must be M or F");
            }
        }
        if (filter.constituencyId() != null
                && jdbc.queryForObject("SELECT count(*) FROM constituencies WHERE id = :id",
                Map.of("id", filter.constituencyId()), Long.class) == 0) {
            throw new BadRequestException("Constituency " + filter.constituencyId() + " does not exist");
        }
        String nation = filter.nation() != null
                ? oneOf("nation", filter.nation(), "SELECT DISTINCT nation FROM constituencies WHERE nation IS NOT NULL ORDER BY 1")
                : null;
        String status = filter.citizenStatus() != null
                ? oneOf("citizenStatus", filter.citizenStatus(), "SELECT code FROM citizen_status ORDER BY 1")
                : null;
        return new StatisticsFilter(filter.constituencyId(), nation, minAge, maxAge, sex, status,
                filter.voterStatus());
    }

    private String oneOf(String name, String value, String sql) {
        List<String> values = jdbc.queryForList(sql, Map.of(), String.class);
        return values.stream().filter(v -> v.equalsIgnoreCase(value.trim())).findFirst()
                .orElseThrow(() -> new BadRequestException("Unknown " + name + " " + value + ", it must be one of "
                        + String.join(", ", values)));
    }

    private static Map<String, Object> filters(StatisticsFilter filter) {
        Map<String, Object> filters = new LinkedHashMap<>();
        putIfSet(filters, "constituencyId", filter.constituencyId());
        putIfSet(filters, "nation", filter.nation());
        putIfSet(filters, "minAge", filter.minAge());
        putIfSet(filters, "maxAge", filter.maxAge());
        putIfSet(filters, "sex", filter.sex());
        putIfSet(filters, "citizenStatus", filter.citizenStatus());
        putIfSet(filters, "voterStatus", filter.voterStatus());
        return filters;
    }

    private static void putIfSet(Map<String, Object> map, String key, Object value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    private static Object value(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        return value instanceof Number n && column.equals("constituencyId") ? Integer.valueOf(n.intValue()) : value;
    }

    private static ChangesDto.Counts counts(ResultSet rs, boolean citizens, boolean voters) throws SQLException {
        Long births = citizens ? rs.getLong("births") : null;
        Long deaths = citizens ? rs.getLong("deaths") : null;
        if (!voters) {
            return new ChangesDto.Counts(births, deaths, null, null, null, null, null, null);
        }
        long registrations = rs.getLong("registrations");
        long movesIn = rs.getLong("movesIn");
        long movesOut = rs.getLong("movesOut");
        long removals = rs.getLong("removals");
        long voterDeaths = rs.getLong("voterDeaths");
        // A voter removed after they died left the count when they died, in voterDeaths, so count them once
        long removalsAfterDeath = rs.getLong("removalsAfterDeath");
        return new ChangesDto.Counts(births, deaths, registrations, movesIn, movesOut, removals, voterDeaths,
                registrations + movesIn - movesOut - (removals - removalsAfterDeath) - voterDeaths);
    }

    static ChangesDto.Counts totals(List<ChangesDto.Row> rows, boolean citizens, boolean voters) {
        long[] sums = new long[8];
        for (ChangesDto.Row row : rows) {
            ChangesDto.Counts c = row.changes();
            Long[] values = {c.births(), c.deaths(), c.registrations(), c.movesIn(), c.movesOut(), c.removals(),
                    c.voterDeaths(), c.netVoterChange()};
            for (int i = 0; i < values.length; i++) {
                sums[i] += values[i] != null ? values[i] : 0;
            }
        }
        return new ChangesDto.Counts(citizens ? sums[0] : null, citizens ? sums[1] : null,
                voters ? sums[2] : null, voters ? sums[3] : null, voters ? sums[4] : null, voters ? sums[5] : null,
                voters ? sums[6] : null, voters ? sums[7] : null);
    }

    /**
     * Runs the query, observed as voters.statistics tagged with its kind, citizens, voters or changes, and turns a
     * statement timeout into a QueryTimeoutException, 503 Service Unavailable.
     */
    private <T> T observe(String query, Supplier<T> run) {
        return Observation.createNotStarted("voters.statistics", observations)
                .contextualName("statistics " + query)
                .lowCardinalityKeyValue("query", query)
                .observe(() -> {
                    try {
                        // For this transaction only: JIT compiling these queries takes longer than it saves, and
                        // their hashes and sorts spill to disk with the default work_mem of 4MB
                        jdbc.getJdbcOperations().execute("SET LOCAL jit = off");
                        jdbc.getJdbcOperations().execute("SET LOCAL work_mem = '" + workMem + "'");
                        return run.get();
                    } catch (DataAccessException e) {
                        if (isTimeout(e)) {
                            throw new QueryTimeoutException("The statistics query took too long, add a filter or "
                                    + "group by less", e);
                        }
                        throw e;
                    }
                });
    }

    static boolean isTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof QueryTimeoutException) {
                return true;
            }
            // query_canceled, what PostgreSQL returns when the statement timeout cancels a query
            if (t instanceof SQLException sql && "57014".equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }
}
