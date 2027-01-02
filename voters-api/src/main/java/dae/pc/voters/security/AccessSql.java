package dae.pc.voters.security;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

import java.util.List;

/**
 * An Access as a SQL condition on a constituency id column, for the aggregate statistics' native queries, see
 * service.AggregateStatisticsService. It is the same rule as AccessControl.restriction, in SQL:
 * <ul>
 *   <li>access to everything, national access with no constituency excluded: no condition, TRUE</li>
 *   <li>national access with constituencies excluded: {@code (column IS NULL OR column NOT IN (:excluded))}, every
 *   constituency but the excluded ones, and records in no constituency, as ResourcePolicy.unplaced</li>
 *   <li>access to some constituencies: {@code column IN (:included)}</li>
 *   <li>no access, or only to the user's own records, Access.own: null, the caller refuses with 403 Forbidden, as an
 *   aggregate of a user's own and their children's records isn't a statistic</li>
 * </ul>
 * The constituency ids are bind parameters, never part of the SQL text.
 */
public final class AccessSql {

    private AccessSql() {
    }

    /**
     * The condition, null if the access allows no constituency's records, with its parameter added to params.
     *
     * @param column the constituency id column, e.g. p.constituency_id
     * @param param  the name of the parameter holding the constituency ids, unique in the query
     */
    public static String condition(Access access, String column, String param, MapSqlParameterSource params) {
        if (access == null) {
            return null;
        }
        if (access.isAll()) {
            return "TRUE";
        }
        if (access.national()) {
            params.addValue(param, List.copyOf(access.constituencies()));
            return "(" + column + " IS NULL OR " + column + " NOT IN (:" + param + "))";
        }
        if (access.constituencies().isEmpty()) {
            return null;
        }
        params.addValue(param, List.copyOf(access.constituencies()));
        return column + " IN (:" + param + ")";
    }
}
