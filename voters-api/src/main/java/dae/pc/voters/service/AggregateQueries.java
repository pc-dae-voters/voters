package dae.pc.voters.service;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

/**
 * Builds the aggregate statistics' SQL, see AggregateStatisticsService and docs/spec/aggregates.md. Every value is a
 * bind parameter, the SQL text is only ever made from the fixed fragments here, picked by enums, and the access
 * conditions from security.AccessSql, whose constituency ids are bind parameters too.
 * <p>
 * A citizen's constituency is their domicile, the same rule as Domicile.citizenIn, which the services' access policies
 * use: their voter registration's address's constituency, or, if they are not registered, e.g. children, their mother's
 * registration's, or else their father's. Domicile.citizenIn puts a child whose parents live apart in both parents'
 * constituencies, here they are counted once, in their mother's, so each citizen is in one group, and the access
 * condition is only met if the caller can read that constituency.
 */
final class AggregateQueries {

    private AggregateQueries() {
    }

    // Each voter registration's constituency, computed once and materialised, as the people CTE looks registrations
    // up three times, for the citizen and each parent. Joining the address_constituencies view three times makes the
    // planner cost its postcode subquery for every row and pick plans that take minutes on a million citizens
    // And each removed registration's constituency, the last one the citizen was removed from, as the voters table no
    // longer has it, so a citizen removed since :asOf is counted where they were registered when removed
    private static final String REGISTRATIONS = """
            registrations AS MATERIALIZED (
                SELECT v.id, v.citizen_id, v.open_register, v.registration_date, ac.constituency_id
                FROM voters v
                LEFT JOIN address_constituencies ac ON ac.address_id = v.address_id
            ),
            removals AS MATERIALIZED (
                SELECT DISTINCT ON (citizen_id) citizen_id, from_constituency_id
                FROM voter_events WHERE event = 'REMOVED'
                ORDER BY citizen_id, id DESC
            )""";

    // Each citizen's domicile, see the class comment, with what the counts are grouped and filtered by. Their birth
    // date and parents are from their birth record, the earliest if there are more, as the Citizen entity's birthDate.
    // Whether they were registered on :asOf: a citizen who was never removed from the register was registered if they
    // have a registration now, dated or with a REGISTERED event by then. A citizen who was removed, and maybe registered
    // again, was registered if their last REGISTERED or REMOVED event by then, in the order they happened, is a
    // registration. A citizen registered on :asOf without a registration now was removed since, and is counted in the
    // constituency they were removed from. The domicile of everyone else is the same as Domicile.citizenIn's
    private static final String PEOPLE = """
            %1$s AS (
                SELECT p0.*,
                       CASE WHEN p0.voter_id IS NOT NULL THEN p0.voter_constituency_id
                            WHEN p0.registered THEN p0.removed_constituency_id
                            ELSE p0.parent_constituency_id END AS constituency_id
                FROM (
                    SELECT c.id, c.gender, c.status_id, c.died, b.born, v.id AS voter_id, v.open_register,
                           CASE WHEN r.citizen_id IS NULL THEN
                                    v.id IS NOT NULL AND (v.registration_date <= %2$s OR EXISTS (
                                        SELECT 1 FROM voter_events e
                                        WHERE e.citizen_id = c.id AND e.event = 'REGISTERED' AND e.event_date <= %2$s))
                                ELSE COALESCE((
                                    SELECT e.event = 'REGISTERED' FROM voter_events e
                                    WHERE e.citizen_id = c.id AND e.event IN ('REGISTERED', 'REMOVED')
                                      AND e.event_date <= %2$s
                                    ORDER BY e.id DESC LIMIT 1), FALSE) END AS registered,
                           v.constituency_id AS voter_constituency_id,
                           r.from_constituency_id AS removed_constituency_id,
                           COALESCE(m.constituency_id, f.constituency_id) AS parent_constituency_id
                    FROM citizen c
                    LEFT JOIN LATERAL (SELECT min(date) AS born, min(mother_id) AS mother_id, min(father_id) AS father_id
                                       FROM births WHERE citizen_id = c.id) b ON TRUE
                    LEFT JOIN registrations v ON v.citizen_id = c.id
                    LEFT JOIN removals r ON r.citizen_id = c.id
                    LEFT JOIN registrations m ON m.citizen_id = b.mother_id
                    LEFT JOIN registrations f ON f.citizen_id = b.father_id
                    WHERE %3$s
                ) p0
            )""";

    // The citizens who may be domiciled in the :narrow constituencies, registered or removed there or with a parent
    // registered there, so a query for a few constituencies, e.g. a constituency officer's, looks them up by index
    // rather than working out every citizen's domicile. The domicile is still checked, this is a superset
    private static final String NARROW = """
            c.id IN (SELECT citizen_id FROM registrations WHERE constituency_id IN (:narrow)
                     UNION ALL
                     SELECT citizen_id FROM removals WHERE from_constituency_id IN (:narrow)
                     UNION ALL
                     SELECT b2.citizen_id FROM births b2 JOIN registrations r2 ON r2.citizen_id = b2.mother_id
                     WHERE r2.constituency_id IN (:narrow)
                     UNION ALL
                     SELECT b2.citizen_id FROM births b2 JOIN registrations r2 ON r2.citizen_id = b2.father_id
                     WHERE r2.constituency_id IN (:narrow))""";

    /**
     * @param registeredOn the date whether each citizen was registered is worked out on, :asOf for the counts
     */
    private static String people(String name, String registeredOn, List<String> where) {
        return REGISTRATIONS + ",\n" + PEOPLE.formatted(name, registeredOn,
                where.isEmpty() ? "TRUE" : String.join(" AND ", where));
    }

    static final String AGE = "date_part('year', age(CAST(:asOf AS date), p.born))";

    static final String VOTER_STATUS = "CASE WHEN NOT p.registered THEN 'NOT_REGISTERED' "
            + "WHEN p.open_register THEN 'OPEN_REGISTER' ELSE 'EDITED_REGISTER' END";

    static String ageBand() {
        StringBuilder sql = new StringBuilder("CASE WHEN p.born IS NULL THEN NULL");
        for (AgeBand band : AgeBand.values()) {
            if (band.max() != null) {
                sql.append(" WHEN ").append(AGE).append(" <= ").append(band.max())
                        .append(" THEN '").append(band.label()).append("'");
            } else {
                sql.append(" ELSE '").append(band.label()).append("'");
            }
        }
        return sql.append(" END").toString();
    }

    /**
     * The columns a group adds to a citizens or voters count's rows, aliased as the row's keys.
     */
    static List<String> columns(StatisticsGroup group) {
        return switch (group) {
            case CONSTITUENCY -> List.of("p.constituency_id AS \"constituencyId\"", "k.name AS \"constituency\"");
            case NATION -> List.of("k.nation AS \"nation\"");
            case AGE_BAND -> List.of(ageBand() + " AS \"ageBand\"");
            case SEX -> List.of("p.gender AS \"sex\"");
            case CITIZEN_STATUS -> List.of("cs.code AS \"citizenStatus\"");
            case VOTER_STATUS -> List.of(VOTER_STATUS + " AS \"voterStatus\"");
        };
    }

    /**
     * The SQL counting citizens, or if voters, the citizens registered to vote, alive on :asOf, in the groups, that the
     * access condition allows and match the filter, at most :limit rows.
     *
     * @param access the access condition on p.constituency_id, see security.AccessSql
     * @param narrow the only constituencies the result can have, e.g. the constituencyId filter's or the only ones the
     *               caller can read, to look their citizens up by index, null if it can have any
     */
    static String count(boolean voters, List<StatisticsGroup> groups, StatisticsFilter filter, String access,
                        List<Integer> narrow, MapSqlParameterSource params) {
        List<String> columns = new ArrayList<>();
        groups.forEach(g -> columns.addAll(columns(g)));
        List<String> where = new ArrayList<>(List.of(
                "(p.died IS NULL OR p.died > :asOf)",
                "(p.born IS NULL OR p.born <= :asOf)",
                access));
        if (voters) {
            where.add("p.registered");
        }
        addFilters(filter, where, params);

        StringBuilder sql = new StringBuilder("WITH ")
                .append(people("people", ":asOf", peopleWhere(voters, narrow, params)))
                .append("\nSELECT ");
        columns.forEach(c -> sql.append(c).append(", "));
        sql.append("count(*) AS n\nFROM people p\n")
                .append("LEFT JOIN constituencies k ON k.id = p.constituency_id\n")
                .append("LEFT JOIN citizen_status cs ON cs.id = p.status_id\n")
                .append("WHERE ").append(String.join("\n  AND ", where));
        if (!columns.isEmpty()) {
            StringJoiner positions = new StringJoiner(", ");
            for (int i = 1; i <= columns.size(); i++) {
                positions.add(String.valueOf(i));
            }
            sql.append("\nGROUP BY ").append(positions)
                    .append("\nORDER BY ").append(orderBy(groups, columns.size()));
        }
        return sql.append("\nLIMIT :limit").toString();
    }

    private static List<String> peopleWhere(boolean voters, List<Integer> narrow, MapSqlParameterSource params) {
        List<String> where = new ArrayList<>();
        if (voters) {
            // Registered now, or removed since :asOf
            where.add("(v.id IS NOT NULL OR r.citizen_id IS NOT NULL)");
        }
        if (narrow != null) {
            params.addValue("narrow", narrow.isEmpty() ? List.of(-1) : List.copyOf(narrow));
            where.add(NARROW);
        }
        return where;
    }

    // Constituencies by name rather than id, so the column after the id, nulls, unknown values, last
    private static String orderBy(List<StatisticsGroup> groups, int count) {
        StringJoiner order = new StringJoiner(", ");
        int position = 1;
        for (StatisticsGroup group : groups) {
            if (group == StatisticsGroup.CONSTITUENCY) {
                order.add((position + 1) + " NULLS LAST").add(position + " NULLS LAST");
                position += 2;
            } else {
                order.add(position + " NULLS LAST");
                position++;
            }
        }
        return order.toString();
    }

    private static void addFilters(StatisticsFilter filter, List<String> where, MapSqlParameterSource params) {
        if (filter.constituencyId() != null) {
            where.add("p.constituency_id = :constituencyId");
            params.addValue("constituencyId", filter.constituencyId());
        }
        if (filter.nation() != null) {
            where.add("lower(k.nation) = lower(:nation)");
            params.addValue("nation", filter.nation());
        }
        if (filter.minAge() != null) {
            where.add("p.born IS NOT NULL AND " + AGE + " >= :minAge");
            params.addValue("minAge", filter.minAge());
        }
        if (filter.maxAge() != null) {
            where.add("p.born IS NOT NULL AND " + AGE + " <= :maxAge");
            params.addValue("maxAge", filter.maxAge());
        }
        if (filter.sex() != null) {
            where.add("p.gender = :sex");
            params.addValue("sex", filter.sex());
        }
        if (filter.citizenStatus() != null) {
            where.add("lower(cs.code) = lower(:citizenStatus)");
            params.addValue("citizenStatus", filter.citizenStatus());
        }
        if (filter.voterStatus() != null) {
            where.add(VOTER_STATUS + " = :voterStatus");
            params.addValue("voterStatus", filter.voterStatus().name());
        }
    }

    /**
     * The measures of the changes between two dates, the columns of changes' rows. removalsAfterDeath, the removals of
     * voters who had died by the day they were removed, isn't a column of the response: those voters left the register's
     * counts when they died, in voterDeaths, so the net change doesn't subtract their removal again.
     */
    static final List<String> MEASURES = List.of("births", "deaths", "registrations", "movesIn", "movesOut", "removals",
            "voterDeaths", "removalsAfterDeath");

    /**
     * The SQL counting the changes between :from and :to, inclusive, by constituency or nation. A measure whose access
     * condition is null isn't counted, its column is 0.
     *
     * @param citizenAccess the access condition for births and deaths, on the column {@code %s}, null for none
     * @param voterAccess   the access condition for the voter measures, on the column {@code %s}, null for none
     * @param filter        only its constituencyId and nation are used
     */
    static String changes(StatisticsGroup group, StatisticsFilter filter, AccessCondition citizenAccess, AccessCondition voterAccess,
                          MapSqlParameterSource params) {
        if (group != StatisticsGroup.CONSTITUENCY && group != StatisticsGroup.NATION) {
            throw new IllegalArgumentException("Changes are grouped by constituency or nation");
        }
        // The moves that cross from one group to another, not those within a group
        String crosses = group == StatisticsGroup.CONSTITUENCY
                ? "e.from_constituency_id IS DISTINCT FROM e.to_constituency_id"
                : "kf.nation IS DISTINCT FROM kt.nation";
        List<String> parts = new ArrayList<>();
        if (citizenAccess != null) {
            parts.add("SELECT constituency_id, 'births' AS measure FROM changed WHERE born BETWEEN :from AND :to AND "
                    + citizenAccess.on("constituency_id"));
            parts.add("SELECT constituency_id, 'deaths' FROM changed WHERE died BETWEEN :from AND :to AND "
                    + citizenAccess.on("constituency_id"));
        }
        if (voterAccess != null) {
            parts.add("SELECT constituency_id, 'voterDeaths' FROM changed WHERE registered "
                    + "AND died BETWEEN :from AND :to AND " + voterAccess.on("constituency_id"));
            parts.add("SELECT e.to_constituency_id, 'registrations' FROM voter_events e WHERE e.event = 'REGISTERED' "
                    + "AND e.event_date BETWEEN :from AND :to AND " + voterAccess.on("e.to_constituency_id"));
            String moves = " FROM voter_events e LEFT JOIN constituencies kf ON kf.id = e.from_constituency_id "
                    + "LEFT JOIN constituencies kt ON kt.id = e.to_constituency_id WHERE e.event = 'MOVED' "
                    + "AND e.event_date BETWEEN :from AND :to AND " + crosses + " AND ";
            parts.add("SELECT e.to_constituency_id, 'movesIn'" + moves + voterAccess.on("e.to_constituency_id"));
            parts.add("SELECT e.from_constituency_id, 'movesOut'" + moves + voterAccess.on("e.from_constituency_id"));
            parts.add("SELECT e.from_constituency_id, 'removals' FROM voter_events e WHERE e.event = 'REMOVED' "
                    + "AND e.event_date BETWEEN :from AND :to AND " + voterAccess.on("e.from_constituency_id"));
            parts.add("SELECT e.from_constituency_id, 'removalsAfterDeath' FROM voter_events e "
                    + "JOIN citizen dc ON dc.id = e.citizen_id AND dc.died <= e.event_date WHERE e.event = 'REMOVED' "
                    + "AND e.event_date BETWEEN :from AND :to AND " + voterAccess.on("e.from_constituency_id"));
        }
        if (parts.isEmpty()) {
            throw new IllegalArgumentException("No measure can be counted without access to citizens or voters");
        }

        List<String> where = new ArrayList<>();
        if (filter.constituencyId() != null) {
            where.add("x.constituency_id = :constituencyId");
            params.addValue("constituencyId", filter.constituencyId());
        }
        if (filter.nation() != null) {
            where.add("lower(k.nation) = lower(:nation)");
            params.addValue("nation", filter.nation());
        }

        StringBuilder sql = new StringBuilder("WITH ")
                .append(people("changed", "c.died - 1", List.of("(c.died BETWEEN :from AND :to "
                        + "OR c.id IN (SELECT citizen_id FROM births WHERE date BETWEEN :from AND :to))")))
                .append(",\ncounted (constituency_id, measure) AS (\n    ")
                .append(String.join("\n    UNION ALL ", parts))
                .append("\n)\nSELECT ")
                .append(group == StatisticsGroup.CONSTITUENCY
                        ? "x.constituency_id AS \"constituencyId\", k.name AS \"constituency\""
                        : "k.nation AS \"nation\"");
        for (String measure : MEASURES) {
            sql.append(",\n       count(*) FILTER (WHERE x.measure = '").append(measure).append("') AS \"")
                    .append(measure).append("\"");
        }
        sql.append("\nFROM counted x\nLEFT JOIN constituencies k ON k.id = x.constituency_id");
        if (!where.isEmpty()) {
            sql.append("\nWHERE ").append(String.join(" AND ", where));
        }
        sql.append(group == StatisticsGroup.CONSTITUENCY
                ? "\nGROUP BY 1, 2\nORDER BY 2 NULLS LAST, 1 NULLS LAST"
                : "\nGROUP BY 1\nORDER BY 1 NULLS LAST");
        return sql.append("\nLIMIT :limit").toString();
    }

    /**
     * An access condition for a column, see security.AccessSql.
     */
    @FunctionalInterface
    interface AccessCondition {
        String on(String column);
    }
}
