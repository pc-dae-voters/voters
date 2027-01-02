package dae.pc.voters.security;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AccessSql, an Access as a SQL condition on a constituency id column.
 */
@SuppressWarnings("unchecked")
class AccessSqlTest {

    private final MapSqlParameterSource params = new MapSqlParameterSource();

    @Test
    void accessToEverythingHasNoCondition() {
        assertThat(AccessSql.condition(Access.ALL, "p.constituency_id", "access", params)).isEqualTo("TRUE");
        assertThat(params.getParameterNames()).isEmpty();
    }

    @Test
    void nationalAccessExcludesTheListedConstituenciesButKeepsThoseInNone() {
        String sql = AccessSql.condition(Access.allExcept(Set.of(7, 9)), "p.constituency_id", "access", params);
        assertThat(sql).isEqualTo("(p.constituency_id IS NULL OR p.constituency_id NOT IN (:access))");
        assertThat((List<Object>) params.getValue("access")).containsExactlyInAnyOrder(7, 9);
    }

    @Test
    void constituencyAccessIsToTheListedConstituenciesOnly() {
        String sql = AccessSql.condition(Access.only(Set.of(5)), "e.to_constituency_id", "voterAccess", params);
        assertThat(sql).isEqualTo("e.to_constituency_id IN (:voterAccess)");
        assertThat((List<Object>) params.getValue("voterAccess")).containsExactly(5);
    }

    @Test
    void noAccessOrOnlyToTheirOwnRecordsHasNoCondition() {
        assertThat(AccessSql.condition(Access.NONE, "c", "access", params)).isNull();
        assertThat(AccessSql.condition(Access.OWN, "c", "access", params)).isNull();
        assertThat(AccessSql.condition(null, "c", "access", params)).isNull();
    }

    @Test
    void theConstituencyIdsAreParametersNotSql() {
        String sql = AccessSql.condition(Access.only(Set.of(12345)), "c", "access", params);
        assertThat(sql).doesNotContain("12345");
    }
}
