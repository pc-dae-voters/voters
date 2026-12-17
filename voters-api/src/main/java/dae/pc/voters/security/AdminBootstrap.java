package dae.pc.voters.security;

import dae.pc.voters.entity.Role;
import dae.pc.voters.entity.Scope;
import dae.pc.voters.entity.User;
import dae.pc.voters.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Adds the administrator, voters.security.admin-username, default admin, if there isn't a user with that name, and
 * gives it every role nationally in every scope, on every start, so it has new scopes and roles too.
 * <p>
 * If VOTERS_ADMIN_PASSWORD is set, it's always the administrator's password: it's reset to it on every start if it
 * differs, which signs the administrator out everywhere, and it can't be changed through the API, see
 * isPasswordManaged. Otherwise the administrator is added with a random password, which is logged, and can be changed.
 * <p>
 * If VOTERS_SIMULATOR_PASSWORD is set, the simulator's user, voters.security.simulator-username, default simulator, is
 * added too, with that password, which always wins in the same way, and READ, CREATE and UPDATE nationally in the voters,
 * registrars and citizens scopes, so the simulator records births, deaths, marriages, moves and registrations through
 * the API, see docs/spec/elections.md section 10.5.
 * <p>
 * If it can't add them when the API starts, e.g. on the EKS cluster, where the API starts before the manager VM has
 * created the tables in the new RDS database, it tries again every voters.security.bootstrap-retry, default a minute,
 * until it has, so the administrator can sign in once the tables exist, without restarting the API.
 */
@Component
public class AdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final UserRepository userRepository;
    private final AccessControl accessControl;
    private final PasswordEncoder passwordEncoder;
    private final TransactionTemplate transaction;
    private final String username;
    private final String password;
    private final String simulatorUsername;
    private final String simulatorPassword;
    private volatile boolean adminAdded;
    private volatile boolean simulatorAdded;
    private volatile boolean failedBefore;

    /** The simulator's scopes, each with READ, CREATE and UPDATE nationally. */
    static final List<String> SIMULATOR_SCOPES = List.of("voters", "registrars", "citizens");

    public AdminBootstrap(UserRepository userRepository, AccessControl accessControl, PasswordEncoder passwordEncoder,
                          PlatformTransactionManager transactionManager,
                          @Value("${voters.security.admin-username:admin}") String username,
                          @Value("${voters.security.admin-password:}") String password,
                          @Value("${voters.security.simulator-username:simulator}") String simulatorUsername,
                          @Value("${voters.security.simulator-password:}") String simulatorPassword) {
        this.userRepository = userRepository;
        this.accessControl = accessControl;
        this.passwordEncoder = passwordEncoder;
        this.transaction = new TransactionTemplate(transactionManager);
        this.username = username;
        this.password = password;
        this.simulatorUsername = simulatorUsername;
        this.simulatorPassword = simulatorPassword;
        this.simulatorAdded = simulatorPassword.isBlank();
    }

    /**
     * Whether the administrator, and the simulator's user if its password is set, have been added or updated.
     */
    public boolean isDone() {
        return adminAdded && simulatorAdded;
    }

    /**
     * Whether the user's password is VOTERS_ADMIN_PASSWORD, so it can't be changed through the API.
     */
    public boolean isPasswordManaged(User user) {
        return !password.isBlank() && username.equals(user.getUsername())
                || !simulatorPassword.isBlank() && simulatorUsername.equals(user.getUsername());
    }

    @Override
    public void run(ApplicationArguments args) {
        bootstrap();
    }

    /**
     * Tries again to add the users it couldn't add when the API started, until it has.
     */
    @Scheduled(initialDelayString = "${voters.security.bootstrap-retry:PT1M}",
            fixedDelayString = "${voters.security.bootstrap-retry:PT1M}")
    public void retry() {
        if (!isDone()) {
            bootstrap();
        }
    }

    synchronized void bootstrap() {
        if (!adminAdded) {
            try {
                transaction.executeWithoutResult(status -> addAdmin());
                adminAdded = true;
            } catch (RuntimeException e) {
                // E.g. the users tables haven't been created yet, see README.md, the API still starts
                failed("Can't add the administrator user " + username, e);
            }
        }
        if (!simulatorAdded) {
            try {
                transaction.executeWithoutResult(status -> addSimulator());
                simulatorAdded = true;
            } catch (RuntimeException e) {
                failed("Can't add the simulator user " + simulatorUsername, e);
            }
        }
        if (isDone() && failedBefore) {
            failedBefore = false;
            log.info("Added the users it couldn't add when the API started, the database's tables exist now");
        }
    }

    /**
     * Logs the first failure as an error, and the retries' failures, every minute until the tables exist, at debug.
     */
    private void failed(String message, RuntimeException e) {
        if (failedBefore) {
            log.debug("{}, trying again: {}", message, e.getMessage());
        } else {
            log.error("{}, trying again every voters.security.bootstrap-retry, default a minute, until the database's "
                    + "tables exist, see bin/create-tables.sh: {}", message, e.getMessage());
        }
        failedBefore = true;
    }

    private void addAdmin() {
        List<String> roles = accessControl.roles().stream().sorted(Comparator.comparing(Role::getId))
                .map(Role::getName).toList();
        List<Scope> scopeList = accessControl.scopes();
        if (roles.isEmpty() || scopeList.isEmpty()) {
            // The tables are being created, an administrator without roles couldn't do anything
            throw new IllegalStateException("the roles or scopes table is empty, see db/roles.sql and db/scopes.sql");
        }
        Map<String, Object> scopes = new LinkedHashMap<>();
        for (Scope scope : scopeList) {
            scopes.put(scope.getName(), Map.of("national", roles));
        }
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("scopes", scopes);
        accessControl.parse(context);

        User existing = userRepository.findByUsername(username).orElse(null);
        if (existing != null) {
            if (!context.equals(existing.getContext())) {
                existing.setContext(context);
                log.info("Gave the administrator user {} every role nationally in every scope", username);
            }
            if (!password.isBlank() && !passwordEncoder.matches(password, existing.getPassword())) {
                existing.setPassword(passwordEncoder.encode(password));
                existing.setTokenVersion(existing.getTokenVersion() + 1);
                log.info("Set the administrator user {}'s password to the value of VOTERS_ADMIN_PASSWORD, signing it out "
                        + "everywhere", username);
            }
            return;
        }

        String adminPassword = password;
        if (adminPassword.isBlank()) {
            byte[] random = new byte[18];
            new SecureRandom().nextBytes(random);
            adminPassword = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            log.warn("Added the administrator user {} with the password {} , set VOTERS_ADMIN_PASSWORD to choose it, "
                    + "or change it with POST /api/auth/password", username, adminPassword);
        } else {
            // Not the password itself, which is a secret, but where it comes from
            log.info("Added the administrator user {}, its password is the value of the VOTERS_ADMIN_PASSWORD "
                    + "environment variable, the voters-db secret's ADMIN_PASSWORD on a cluster", username);
        }
        User admin = new User();
        admin.setUsername(username);
        admin.setPassword(passwordEncoder.encode(adminPassword));
        admin.setContext(context);
        userRepository.save(admin);
    }

    private void addSimulator() {
        Map<String, Object> scopes = new LinkedHashMap<>();
        for (String scope : SIMULATOR_SCOPES) {
            scopes.put(scope, Map.of("national", List.of("READ", "CREATE", "UPDATE")));
        }
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("scopes", scopes);
        accessControl.parse(context);

        User user = userRepository.findByUsername(simulatorUsername).orElse(null);
        if (user == null) {
            user = new User();
            user.setUsername(simulatorUsername);
            user.setContext(context);
            user.setPassword(passwordEncoder.encode(simulatorPassword));
            userRepository.save(user);
            log.info("Added the simulator user {}", simulatorUsername);
            return;
        }
        if (!context.equals(user.getContext())) {
            user.setContext(context);
            log.info("Gave the simulator user {} its roles", simulatorUsername);
        }
        if (!passwordEncoder.matches(simulatorPassword, user.getPassword())) {
            user.setPassword(passwordEncoder.encode(simulatorPassword));
            user.setTokenVersion(user.getTokenVersion() + 1);
            log.info("Reset the simulator user {}'s credentials, signing it out", simulatorUsername);
        }
    }
}
