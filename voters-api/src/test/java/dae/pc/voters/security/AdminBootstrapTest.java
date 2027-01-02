package dae.pc.voters.security;

import dae.pc.voters.entity.Role;
import dae.pc.voters.entity.Scope;
import dae.pc.voters.entity.User;
import dae.pc.voters.repository.ConstituencyRepository;
import dae.pc.voters.repository.RoleRepository;
import dae.pc.voters.repository.ScopeRepository;
import dae.pc.voters.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.data.domain.Sort;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AdminBootstrap adds the administrator and the reader when the API starts, or, if the tables don't exist yet, when they
 * do, and keeps the reader's and the real people's passwords the same as the administrator's.
 */
class AdminBootstrapTest {

    private RoleRepository roles;
    private ScopeRepository scopes;
    private UserRepository users;
    private PlatformTransactionManager transactions;
    /** Whether the manager VM has created the tables. */
    private final AtomicBoolean tablesExist = new AtomicBoolean();
    /** The users table, by username. */
    private final Map<String, User> saved = new HashMap<>();

    private static Role role(int id, String name) {
        Role role = new Role();
        role.setId(id);
        role.setName(name);
        role.setPermissions(new String[]{"READ"});
        return role;
    }

    private static Scope scope(String name) {
        Scope scope = new Scope();
        scope.setName(name);
        scope.setConstituencyScoped(false);
        scope.setResources(Map.of(name, List.of("READ", "CREATE", "UPDATE")));
        return scope;
    }

    private static InvalidDataAccessResourceUsageException missingTable() {
        return new InvalidDataAccessResourceUsageException("relation \"roles\" does not exist");
    }

    @BeforeEach
    void setUp() {
        roles = mock(RoleRepository.class);
        scopes = mock(ScopeRepository.class);
        users = mock(UserRepository.class);
        transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        tablesExist.set(true);
        when(roles.findAll()).thenAnswer(i -> {
            requireTables();
            return List.of(role(1, "READ"), role(2, "CREATE"), role(3, "UPDATE"));
        });
        when(scopes.findAll(any(Sort.class))).thenAnswer(i -> {
            requireTables();
            return List.of(scope("voters"), scope("registrars"), scope("citizens"));
        });
        saved.clear();
        when(users.findByUsername(any())).thenAnswer(i -> {
            requireTables();
            return Optional.ofNullable(saved.get(i.<String>getArgument(0)));
        });
        when(users.save(any())).thenAnswer(i -> {
            User user = i.getArgument(0);
            saved.put(user.getUsername(), user);
            return user;
        });
    }

    private static User user(int id, String username, String password) {
        User user = new User();
        user.setId(id);
        user.setUsername(username);
        user.setPassword(password);
        return user;
    }

    private void requireTables() {
        if (!tablesExist.get()) {
            throw missingTable();
        }
    }

    @SuppressWarnings("deprecation")
    private AdminBootstrap bootstrap(String simulatorPassword) {
        return bootstrap("secret", simulatorPassword);
    }

    @SuppressWarnings("deprecation")
    private AdminBootstrap bootstrap(String adminPassword, String simulatorPassword) {
        return bootstrap(adminPassword, simulatorPassword, "reader");
    }

    @SuppressWarnings("deprecation")
    private AdminBootstrap bootstrap(String adminPassword, String simulatorPassword, String readerUsername) {
        AccessControl accessControl = new AccessControl(scopes, roles, mock(ConstituencyRepository.class));
        return new AdminBootstrap(users, accessControl, NoOpPasswordEncoder.getInstance(), transactions,
                "admin", adminPassword, "simulator", simulatorPassword, readerUsername);
    }

    @Test
    void addsTheAdministratorWhenTheApiStarts() {
        AdminBootstrap bootstrap = bootstrap("");

        bootstrap.run(null);

        assertThat(bootstrap.isDone()).isTrue();
        verify(users).save(argThat((User u) -> u.getUsername().equals("admin") && u.getPassword().equals("secret")));
        bootstrap.retry();
        verify(users, times(1)).save(argThat((User u) -> u.getUsername().equals("admin")));
        verify(users, times(2)).save(any());
    }

    @Test
    void addsTheAdministratorOnceTheTablesExist() {
        tablesExist.set(false);
        AdminBootstrap bootstrap = bootstrap("");

        bootstrap.run(null);
        bootstrap.retry();

        assertThat(bootstrap.isDone()).isFalse();
        verify(users, never()).save(any());

        tablesExist.set(true);
        bootstrap.retry();

        assertThat(bootstrap.isDone()).isTrue();
        verify(users).save(argThat((User u) -> u.getUsername().equals("admin")));
    }

    @Test
    void waitsForTheRolesAndScopes() {
        // The tables exist, but create-tables.sh hasn't added their rows yet
        when(roles.findAll()).thenAnswer(i -> List.of());
        when(scopes.findAll(any(Sort.class))).thenAnswer(i -> List.of());
        AdminBootstrap bootstrap = bootstrap("");

        bootstrap.run(null);

        assertThat(bootstrap.isDone()).isFalse();
        verify(users, never()).save(any());
    }

    @Test
    void addsTheSimulatorOnceTheTablesExist() {
        tablesExist.set(false);
        AdminBootstrap bootstrap = bootstrap("sim-secret");

        bootstrap.run(null);
        assertThat(bootstrap.isDone()).isFalse();

        tablesExist.set(true);
        bootstrap.retry();

        assertThat(bootstrap.isDone()).isTrue();
        verify(users).save(argThat((User u) -> u.getUsername().equals("admin")));
        verify(users).save(argThat((User u) -> u.getUsername().equals("simulator")));
    }

    @Test
    void addsTheReaderWithReadInEveryScopeAndTheAdministratorsPassword() {
        AdminBootstrap bootstrap = bootstrap("");

        bootstrap.run(null);

        User reader = saved.get("reader");
        assertThat(reader).isNotNull();
        assertThat(reader.getPassword()).isEqualTo("secret");
        assertThat(reader.getCitizen()).isNull();
        assertThat(reader.getContext()).isEqualTo(Map.of("scopes", Map.of(
                "voters", Map.of("national", List.of("READ")),
                "registrars", Map.of("national", List.of("READ")),
                "citizens", Map.of("national", List.of("READ")))));
    }

    @Test
    void givesTheReaderNewScopes() {
        AdminBootstrap bootstrap = bootstrap("");
        bootstrap.run(null);

        when(scopes.findAll(any(Sort.class))).thenAnswer(i -> List.of(scope("voters"), scope("chat")));
        // AccessControl caches the scopes for a minute, a new one starts with the new scopes
        bootstrap = bootstrap("");
        bootstrap.retry();

        assertThat(saved.get("reader").getContext()).isEqualTo(Map.of("scopes", Map.of(
                "voters", Map.of("national", List.of("READ")),
                "chat", Map.of("national", List.of("READ")))));
    }

    @Test
    void theReaderAndTheRealPeopleFollowTheAdministratorsPassword() {
        saved.put("admin", user(1, "admin", "old"));
        saved.put("reader", user(2, "reader", "old"));
        when(users.findRealPersonIds()).thenReturn(List.of(42));
        when(users.setRealPeoplesPassword(anyString())).thenReturn(1);
        AdminBootstrap bootstrap = bootstrap("");

        bootstrap.run(null);

        assertThat(saved.get("admin").getPassword()).isEqualTo("secret");
        assertThat(saved.get("reader").getPassword()).isEqualTo("secret");
        assertThat(saved.get("reader").getTokenVersion()).isEqualTo(1);
        verify(users).setRealPeoplesPassword("secret");
        assertThat(bootstrap.isPasswordManaged(saved.get("admin"))).isTrue();
        assertThat(bootstrap.isPasswordManaged(saved.get("reader"))).isTrue();
        assertThat(bootstrap.isPasswordManaged(user(42, "paul.carlton", "secret"))).isTrue();
        // A citizen's user isn't a real person
        assertThat(bootstrap.isPasswordManaged(user(43, "43", "password-43"))).isFalse();

        // Once they match, nothing changes
        bootstrap.retry();
        assertThat(saved.get("reader").getTokenVersion()).isEqualTo(1);
    }

    @Test
    void nothingChangesWithoutTheAdministratorsPassword() {
        saved.put("admin", user(1, "admin", "admins-own"));
        saved.put("reader", user(2, "reader", "readers-own"));
        when(users.findRealPersonIds()).thenReturn(List.of(42));
        AdminBootstrap bootstrap = bootstrap("", "");

        bootstrap.run(null);

        assertThat(bootstrap.isDone()).isTrue();
        assertThat(saved.get("admin").getPassword()).isEqualTo("admins-own");
        assertThat(saved.get("reader").getPassword()).isEqualTo("readers-own");
        verify(users, never()).setRealPeoplesPassword(any());
        assertThat(bootstrap.isPasswordManaged(saved.get("reader"))).isFalse();
        assertThat(bootstrap.isPasswordManaged(user(42, "paul.carlton", "password-42"))).isFalse();
    }

    @Test
    void stillStartsWithoutTheRealPersonColumn() {
        // bin/upgrade-db.sh hasn't added users.real_person yet
        when(users.setRealPeoplesPassword(anyString())).thenThrow(
                new InvalidDataAccessResourceUsageException("column \"real_person\" does not exist"));
        AdminBootstrap bootstrap = bootstrap("");

        assertThatNoException().isThrownBy(() -> bootstrap.run(null));

        assertThat(bootstrap.isDone()).isTrue();
        assertThat(bootstrap.isPasswordManaged(user(42, "paul.carlton", "password-42"))).isFalse();
    }

    @Test
    void doesNotAddTheReaderUnderTheSimulatorsOrTheAdministratorsName() {
        AdminBootstrap asSimulator = bootstrap("secret", "sim-secret", "simulator");
        asSimulator.run(null);
        asSimulator.retry();

        assertThat(asSimulator.isDone()).isTrue();
        User simulator = saved.get("simulator");
        assertThat(simulator.getPassword()).isEqualTo("sim-secret");
        assertThat(simulator.getTokenVersion()).isZero();
        assertThat(simulator.getContext()).isEqualTo(Map.of("scopes", Map.of(
                "voters", Map.of("national", List.of("READ", "CREATE", "UPDATE")),
                "registrars", Map.of("national", List.of("READ", "CREATE", "UPDATE")),
                "citizens", Map.of("national", List.of("READ", "CREATE", "UPDATE")))));

        saved.clear();
        AdminBootstrap asAdmin = bootstrap("secret", "", "admin");
        asAdmin.run(null);
        asAdmin.retry();

        assertThat(asAdmin.isDone()).isTrue();
        assertThat(saved).containsOnlyKeys("admin");
        assertThat(saved.get("admin").getContext().toString()).contains("CREATE");
    }
}
