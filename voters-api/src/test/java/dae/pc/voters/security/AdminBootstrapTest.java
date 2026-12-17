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

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AdminBootstrap adds the administrator when the API starts, or, if the tables don't exist yet, when they do.
 */
class AdminBootstrapTest {

    private RoleRepository roles;
    private ScopeRepository scopes;
    private UserRepository users;
    private PlatformTransactionManager transactions;
    /** Whether the manager VM has created the tables. */
    private final AtomicBoolean tablesExist = new AtomicBoolean();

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
        when(users.findByUsername(any())).thenAnswer(i -> {
            requireTables();
            return Optional.empty();
        });
    }

    private void requireTables() {
        if (!tablesExist.get()) {
            throw missingTable();
        }
    }

    @SuppressWarnings("deprecation")
    private AdminBootstrap bootstrap(String simulatorPassword) {
        AccessControl accessControl = new AccessControl(scopes, roles, mock(ConstituencyRepository.class));
        return new AdminBootstrap(users, accessControl, NoOpPasswordEncoder.getInstance(), transactions,
                "admin", "secret", "simulator", simulatorPassword);
    }

    @Test
    void addsTheAdministratorWhenTheApiStarts() {
        AdminBootstrap bootstrap = bootstrap("");

        bootstrap.run(null);

        assertThat(bootstrap.isDone()).isTrue();
        verify(users).save(argThat((User u) -> u.getUsername().equals("admin") && u.getPassword().equals("secret")));
        bootstrap.retry();
        verify(users, times(1)).save(any());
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
}
