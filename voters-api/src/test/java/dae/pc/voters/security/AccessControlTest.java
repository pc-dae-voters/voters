package dae.pc.voters.security;

import dae.pc.voters.entity.Role;
import dae.pc.voters.entity.Scope;
import dae.pc.voters.repository.ConstituencyRepository;
import dae.pc.voters.repository.RoleRepository;
import dae.pc.voters.repository.ScopeRepository;
import dae.pc.voters.service.BadRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * AccessControl with the roles and scopes in db/roles.sql and db/scopes.sql.
 */
class AccessControlTest {

    private static final List<String> CRUD = List.of("READ", "CREATE", "UPDATE", "DELETE");

    private AccessControl accessControl;

    private static Role role(int id, String name, String... permissions) {
        Role role = new Role();
        role.setId(id);
        role.setName(name);
        role.setPermissions(permissions);
        return role;
    }

    private static Scope scope(String name, boolean constituencyScoped, Integer defaultRole, Map<String, List<String>> resources) {
        Scope scope = new Scope();
        scope.setName(name);
        scope.setConstituencyScoped(constituencyScoped);
        scope.setDefaultRoleId(defaultRole);
        scope.setResources(resources);
        return scope;
    }

    @BeforeEach
    void setUp() {
        RoleRepository roles = mock(RoleRepository.class);
        when(roles.findAll()).thenReturn(List.of(role(1, "READ", "READ"), role(2, "UPDATE", "READ", "UPDATE"),
                role(3, "CREATE", "READ", "CREATE"), role(4, "DELETE", "READ", "DELETE"),
                role(5, "ADMIN", "READ", "CREATE", "UPDATE", "DELETE"), role(6, "GRANT", "READ", "GRANT"),
                role(7, "REVOKE", "READ", "REVOKE")));
        ScopeRepository scopes = mock(ScopeRepository.class);
        when(scopes.findAll(any(Sort.class))).thenReturn(List.of(
                scope("voters", true, null, Map.of("voters", CRUD, "addresses", CRUD, "citizens", List.of("READ"))),
                scope("registrars", true, null, Map.of("births", CRUD, "deaths", List.of("UPDATE"), "citizens", List.of("READ"))),
                scope("citizens", false, null, Map.of("citizens", CRUD)),
                scope("users", true, null, Map.of("users", List.of("READ", "CREATE", "UPDATE", "DELETE", "GRANT", "REVOKE"))),
                scope("reference", false, 1, Map.of("countries", List.of("READ"))),
                scope("chat", false, null, Map.of("chat", List.of("READ")))));
        ConstituencyRepository constituencies = mock(ConstituencyRepository.class);
        when(constituencies.findAllIds()).thenReturn(List.of(1, 2, 3, 4, 5));
        accessControl = new AccessControl(scopes, roles, constituencies);
    }

    private VoterPrincipal user(Integer citizenId, String context) throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, Object> json = context == null ? Map.of()
                : new com.fasterxml.jackson.databind.ObjectMapper().readValue(context, Map.class);
        return new VoterPrincipal(1, "user", citizenId, citizenId != null ? Set.of(citizenId) : Set.of(),
                accessControl.parse(json));
    }

    @Test
    void citizensCanOnlyReadTheirOwnRecordsAndReferenceData() throws Exception {
        VoterPrincipal citizen = user(42, null);
        assertThat(accessControl.access(citizen, "voters", Operation.READ)).isEqualTo(Access.OWN);
        assertThat(accessControl.access(citizen, "voters", Operation.UPDATE)).isEqualTo(Access.NONE);
        assertThat(accessControl.access(citizen, "citizen-changes", Operation.READ)).isEqualTo(Access.NONE);
        assertThat(accessControl.access(citizen, "countries", Operation.READ)).isEqualTo(Access.ALL);
        Set<String> readable = new java.util.HashSet<>(AccessControl.OWN_RESOURCES);
        readable.add("countries");
        assertThat(accessControl.permissions(citizen)).containsOnlyKeys(readable)
                .allSatisfy((resource, operations) -> assertThat(operations).containsExactly(Operation.READ));
    }

    @Test
    void administratorsWhoAreNotCitizensHaveNoOwnRecords() throws Exception {
        assertThat(accessControl.access(user(null, null), "voters", Operation.READ)).isEqualTo(Access.NONE);
    }

    @Test
    void constituencyRolesOverrideTheNationalRole() throws Exception {
        VoterPrincipal manager = user(null, """
                {"scopes": {"voters": {"national": "READ", "constituencies": [{"id": 2, "role": "ADMIN"}, {"id": 3, "role": "UPDATE"}]}}}""");
        assertThat(accessControl.access(manager, "voters", Operation.READ)).isEqualTo(Access.ALL);
        assertThat(accessControl.access(manager, "voters", Operation.UPDATE)).isEqualTo(Access.only(Set.of(2, 3)));
        assertThat(accessControl.access(manager, "voters", Operation.DELETE)).isEqualTo(Access.only(Set.of(2)));
        // The scope only allows reading citizens
        assertThat(accessControl.access(manager, "citizens", Operation.UPDATE)).isEqualTo(Access.NONE);
    }

    @Test
    void constituencyRolesCanRemoveNationalAccess() throws Exception {
        VoterPrincipal manager = user(null, """
                {"scopes": {"voters": {"national": "ADMIN", "constituencies": [{"id": 4, "role": "READ"}]}}}""");
        assertThat(accessControl.access(manager, "voters", Operation.READ)).isEqualTo(Access.ALL);
        assertThat(accessControl.access(manager, "voters", Operation.UPDATE)).isEqualTo(Access.allExcept(Set.of(4)));
    }

    @Test
    void accessIsTheUnionOfTheScopes() throws Exception {
        VoterPrincipal user = user(7, """
                {"scopes": {"voters": {"constituencies": [{"id": 1, "role": "READ"}]},
                            "registrars": {"constituencies": [{"id": 2, "role": "ADMIN"}]}}}""");
        assertThat(accessControl.access(user, "citizens", Operation.READ)).isEqualTo(new Access(false, Set.of(1, 2), true));
        assertThat(accessControl.access(user, "deaths", Operation.UPDATE)).isEqualTo(Access.only(Set.of(2)));
    }

    @Test
    void usersHoldTheirRolesAndTheRolesTheyInclude() throws Exception {
        VoterPrincipal manager = user(null, """
                {"scopes": {"voters": {"national": "READ", "constituencies": [{"id": 2, "role": "ADMIN"}]}}}""");
        assertThat(accessControl.holds(manager, "voters", 2, Set.of(5))).isTrue();
        // ADMIN includes UPDATE's permissions
        assertThat(accessControl.holds(manager, "voters", 2, Set.of(2))).isTrue();
        // The national role applies to constituencies without their own roles
        assertThat(accessControl.holds(manager, "voters", 3, Set.of(1))).isTrue();
        assertThat(accessControl.holds(manager, "voters", 3, Set.of(2))).isFalse();
        assertThat(accessControl.holds(manager, "voters", null, Set.of(5))).isFalse();
        assertThat(accessControl.holds(manager, "registrars", 2, Set.of(1))).isFalse();
        // The reference scope's default role
        assertThat(accessControl.holds(manager, "reference", null, Set.of(1))).isTrue();
    }

    @Test
    void contextsAreChecked() {
        assertThatThrownBy(() -> user(null, "{\"scopes\": {\"pets\": {\"national\": 1}}}"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("Unknown scope pets");
        assertThatThrownBy(() -> user(null, "{\"scopes\": {\"citizens\": {\"constituencies\": [{\"id\": 1, \"role\": 1}]}}}"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("only has national roles");
        assertThatThrownBy(() -> user(null, "{\"scopes\": {\"voters\": {\"constituencies\": [{\"id\": 99, \"role\": 1}]}}}"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("Constituency 99");
    }

    @Test
    void theReaderCanReadEverythingAndChangeNothing() throws Exception {
        VoterPrincipal reader = new VoterPrincipal(1, "reader", null, Set.of(),
                accessControl.parse(AdminBootstrap.readerContext(accessControl.scopes())));
        for (String resource : List.of("voters", "addresses", "births", "citizens", "users", "countries", "chat")) {
            assertThat(accessControl.access(reader, resource, Operation.READ)).as(resource).isEqualTo(Access.ALL);
            for (Operation operation : List.of(Operation.CREATE, Operation.UPDATE, Operation.DELETE, Operation.GRANT,
                    Operation.REVOKE)) {
                assertThat(accessControl.access(reader, resource, operation)).as(resource + " " + operation)
                        .isEqualTo(Access.NONE);
            }
        }
        assertThat(accessControl.access(reader, "deaths", Operation.UPDATE)).isEqualTo(Access.NONE);
        assertThat(accessControl.canChat(reader)).isTrue();
    }

    @Test
    void onlyUsersWithChatReadCanChat() throws Exception {
        assertThat(accessControl.canChat(user(42, null))).isFalse();
        assertThat(accessControl.canChat(user(42, """
                {"scopes": {"voters": {"national": "ADMIN"}, "users": {"national": ["GRANT", "REVOKE"]}}}"""))).isFalse();
        assertThat(accessControl.canChat(user(42, """
                {"scopes": {"chat": {"national": "READ"}}}"""))).isTrue();
        // The chat scope is national only
        assertThatThrownBy(() -> user(42, """
                {"scopes": {"chat": {"constituencies": [{"id": 1, "role": "READ"}]}}}"""))
                .isInstanceOf(BadRequestException.class);
    }
}
