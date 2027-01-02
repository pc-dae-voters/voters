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
import java.util.Set;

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
 * The read-only user, voters.security.reader-username, default reader, is added too, and given READ nationally in every
 * scope, including chat, see docs/spec/access-control.md, on every run, so it has new scopes too. It's added with the
 * administrator's password. The real people, the users load-test-people.py marks with users.real_person, have the
 * administrator's password too: when VOTERS_ADMIN_PASSWORD is set, the reader's and the real people's passwords are
 * reset to it every voters.security.bootstrap-retry if they differ, by copying the administrator's password hash,
 * which signs them out everywhere, and they can't be changed through the API. When it isn't set, they're left alone.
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
    private final String readerUsername;
    /** Whether to add the reader, false if its name is blank, or the administrator's or the simulator's. */
    private final boolean readerEnabled;
    private volatile boolean adminAdded;
    private volatile boolean simulatorAdded;
    private volatile boolean readerAdded;
    private volatile boolean failedBefore;
    private volatile boolean realPeopleFailedBefore;
    /** The real people's user ids, as of the last run. */
    private volatile Set<Integer> realPeople = Set.of();

    /** The simulator's scopes, each with READ, CREATE and UPDATE nationally. */
    static final List<String> SIMULATOR_SCOPES = List.of("voters", "registrars", "citizens");

    public AdminBootstrap(UserRepository userRepository, AccessControl accessControl, PasswordEncoder passwordEncoder,
                          PlatformTransactionManager transactionManager,
                          @Value("${voters.security.admin-username:admin}") String username,
                          @Value("${voters.security.admin-password:}") String password,
                          @Value("${voters.security.simulator-username:simulator}") String simulatorUsername,
                          @Value("${voters.security.simulator-password:}") String simulatorPassword,
                          @Value("${voters.security.reader-username:reader}") String readerUsername) {
        this.userRepository = userRepository;
        this.accessControl = accessControl;
        this.passwordEncoder = passwordEncoder;
        this.transaction = new TransactionTemplate(transactionManager);
        this.username = username;
        this.password = password;
        this.simulatorUsername = simulatorUsername;
        this.simulatorPassword = simulatorPassword;
        this.simulatorAdded = simulatorPassword.isBlank();
        this.readerUsername = readerUsername;
        this.readerEnabled = !readerUsername.isBlank() && !readerUsername.equals(username)
                && !readerUsername.equals(simulatorUsername);
        if (!readerUsername.isBlank() && !readerEnabled) {
            // Otherwise the two would overwrite each other's roles and password on every run
            log.warn("Not adding the read-only user, its name, voters.security.reader-username, {}, is the "
                    + "administrator's or the simulator's, choose another", readerUsername);
        }
        this.readerAdded = !readerEnabled;
    }

    /**
     * Whether the administrator, the reader, and the simulator's user if its password is set, have been added or
     * updated.
     */
    public boolean isDone() {
        return adminAdded && simulatorAdded && readerAdded;
    }

    /**
     * Whether the user's password is VOTERS_ADMIN_PASSWORD, or VOTERS_SIMULATOR_PASSWORD, so it can't be changed
     * through the API: the administrator's, the reader's and the real people's, or the simulator's.
     */
    public boolean isPasswordManaged(User user) {
        return !password.isBlank() && (username.equals(user.getUsername())
                || readerEnabled && readerUsername.equals(user.getUsername())
                || user.getId() != null && realPeople.contains(user.getId()))
                || !simulatorPassword.isBlank() && simulatorUsername.equals(user.getUsername());
    }

    @Override
    public void run(ApplicationArguments args) {
        bootstrap();
    }

    /**
     * Tries again to add the users it couldn't add when the API started, until it has, and keeps the reader's roles, and
     * its and the real people's passwords, in step with the scopes and the administrator's password.
     */
    @Scheduled(initialDelayString = "${voters.security.bootstrap-retry:PT1M}",
            fixedDelayString = "${voters.security.bootstrap-retry:PT1M}")
    public void retry() {
        bootstrap();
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
        if (adminAdded && readerEnabled) {
            try {
                transaction.executeWithoutResult(status -> addReader());
                readerAdded = true;
            } catch (RuntimeException e) {
                failed("Can't add the reader user " + readerUsername, e);
            }
        }
        if (adminAdded && !password.isBlank()) {
            syncRealPeople();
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

    /**
     * Adds the reader, or updates its roles, READ nationally in every scope, and, when VOTERS_ADMIN_PASSWORD is set,
     * its password, the administrator's.
     */
    private void addReader() {
        User admin = userRepository.findByUsername(username)
                .orElseThrow(() -> new IllegalStateException("the administrator user " + username + " doesn't exist"));
        Map<String, Object> context = readerContext(accessControl.scopes());
        accessControl.parse(context);

        User reader = userRepository.findByUsername(readerUsername).orElse(null);
        if (reader == null) {
            reader = new User();
            reader.setUsername(readerUsername);
            reader.setContext(context);
            reader.setPassword(admin.getPassword());
            userRepository.save(reader);
            log.info("Added the read-only user {}, its password is the administrator's", readerUsername);
            return;
        }
        if (!context.equals(reader.getContext())) {
            reader.setContext(context);
            log.info("Gave the read-only user {} READ nationally in every scope", readerUsername);
        }
        if (!password.isBlank() && !admin.getPassword().equals(reader.getPassword())) {
            reader.setPassword(admin.getPassword());
            reader.setTokenVersion(reader.getTokenVersion() + 1);
            log.info("Set the read-only user {}'s password to the administrator's, signing it out everywhere",
                    readerUsername);
        }
    }

    /**
     * The reader's context, READ nationally in every scope and nothing else.
     */
    static Map<String, Object> readerContext(List<Scope> scopeList) {
        if (scopeList.isEmpty()) {
            throw new IllegalStateException("the scopes table is empty, see db/scopes.sql");
        }
        Map<String, Object> scopes = new LinkedHashMap<>();
        for (Scope scope : scopeList) {
            scopes.put(scope.getName(), Map.of("national", List.of("READ")));
        }
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("scopes", scopes);
        return context;
    }

    /**
     * Sets the real people's passwords to the administrator's, copying its hash, and notes who they are, for
     * isPasswordManaged. Logs the first failure, e.g. users.real_person doesn't exist as bin/upgrade-db.sh hasn't run
     * yet, as a warning, and the rest at debug.
     */
    private void syncRealPeople() {
        try {
            Integer changed = transaction.execute(status -> {
                String hash = userRepository.findByUsername(username).map(User::getPassword)
                        .orElseThrow(() -> new IllegalStateException("the administrator user " + username + " doesn't exist"));
                int n = userRepository.setRealPeoplesPassword(hash);
                realPeople = Set.copyOf(userRepository.findRealPersonIds());
                return n;
            });
            if (changed != null && changed > 0) {
                log.info("Set {} real people's passwords to the administrator's, signing them out everywhere", changed);
            }
            if (realPeopleFailedBefore) {
                realPeopleFailedBefore = false;
                log.info("Keeping the real people's passwords the same as the administrator's again");
            }
        } catch (RuntimeException e) {
            if (realPeopleFailedBefore) {
                log.debug("Can't set the real people's passwords to the administrator's, trying again: {}", e.getMessage());
            } else {
                log.warn("Can't set the real people's passwords to the administrator's, trying again every "
                        + "voters.security.bootstrap-retry, if the users table has no real_person column run "
                        + "bin/upgrade-db.sh: {}", e.getMessage());
            }
            realPeopleFailedBefore = true;
        }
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
