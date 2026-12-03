package dae.pc.voters.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import dae.pc.voters.service.BadRequestException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GrantsTest {

    private static final Map<String, Integer> ROLES = Map.of("READ", 1, "UPDATE", 2, "ADMIN", 5, "GRANT", 6);
    private static final Function<Object, Integer> ROLE_ID = role -> role instanceof Number n
            ? (ROLES.containsValue(n.intValue()) ? n.intValue() : null) : ROLES.get(String.valueOf(role).toUpperCase());

    @SuppressWarnings("unchecked")
    private static Map<String, Object> json(String json) throws Exception {
        return new ObjectMapper().readValue(json, Map.class);
    }

    @Test
    void parsesRolesByIdOrNameNationallyAndPerConstituency() throws Exception {
        Grants grants = Grants.parse(json("""
                {"scopes": {
                  "voters": {"national": "read", "constituencies": [{"id": 12, "role": "ADMIN"}, {"id": 14, "role": [2, "GRANT"]}]},
                  "users": {"national": [5, 6]}
                }}"""), ROLE_ID);
        assertThat(grants.scope("voters").national()).containsExactly(1);
        assertThat(grants.scope("voters").constituencies()).isEqualTo(Map.of(12, Set.of(5), 14, Set.of(2, 6)));
        assertThat(grants.scope("users").national()).containsExactlyInAnyOrder(5, 6);
        assertThat(grants.scope("locations")).isEqualTo(Grants.ScopeGrant.NONE);
    }

    @Test
    void acceptsTheDesignsListOfScopes() throws Exception {
        Grants grants = Grants.parse(json("""
                {"scopes": [{"voters": [{"national": 1}, {"constituencies": [{"id": 3, "role": 2}]}]}, {"users": {"national": 6}}]}"""),
                ROLE_ID);
        assertThat(grants.scope("voters").national()).containsExactly(1);
        assertThat(grants.scope("voters").constituencies()).isEqualTo(Map.of(3, Set.of(2)));
        assertThat(grants.scope("users").national()).containsExactly(6);
    }

    @Test
    void emptyContextHasNoGrants() {
        assertThat(Grants.parse(Map.of(), ROLE_ID)).isEqualTo(Grants.NONE);
        assertThat(Grants.parse(null, ROLE_ID)).isEqualTo(Grants.NONE);
    }

    @Test
    void rejectsUnknownRolesAndFields() throws Exception {
        assertThatThrownBy(() -> Grants.parse(json("{\"scopes\": {\"voters\": {\"national\": \"OWNER\"}}}"), ROLE_ID))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("Unknown role OWNER");
        assertThatThrownBy(() -> Grants.parse(json("{\"scopes\": {\"voters\": {\"regional\": 1}}}"), ROLE_ID))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("Unknown field regional");
        assertThatThrownBy(() -> Grants.parse(json("{\"scopes\": {\"voters\": {\"constituencies\": [{\"role\": 1}]}}}"), ROLE_ID))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void contextRoundTrips() throws Exception {
        Grants grants = Grants.parse(json("""
                {"scopes": {"voters": {"national": "READ", "constituencies": [{"id": 12, "role": "ADMIN"}]}}}"""), ROLE_ID);
        assertThat(Grants.parse(grants.toContext(), ROLE_ID)).isEqualTo(grants);
        assertThat(grants.toContext().get("scopes")).isEqualTo(
                Map.of("voters", Map.of("national", List.of(1), "constituencies", List.of(Map.of("id", 12, "role", List.of(5))))));
    }
}
