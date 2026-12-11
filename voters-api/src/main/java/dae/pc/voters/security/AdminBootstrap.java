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

    public AdminBootstrap(UserRepository userRepository, AccessControl accessControl, PasswordEncoder passwordEncoder,
                          PlatformTransactionManager transactionManager,
                          @Value("${voters.security.admin-username:admin}") String username,
                          @Value("${voters.security.admin-password:}") String password) {
        this.userRepository = userRepository;
        this.accessControl = accessControl;
        this.passwordEncoder = passwordEncoder;
        this.transaction = new TransactionTemplate(transactionManager);
        this.username = username;
        this.password = password;
    }

    /**
     * Whether the user's password is VOTERS_ADMIN_PASSWORD, so it can't be changed through the API.
     */
    public boolean isPasswordManaged(User user) {
        return !password.isBlank() && username.equals(user.getUsername());
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            transaction.executeWithoutResult(status -> addAdmin());
        } catch (RuntimeException e) {
            // E.g. the users tables haven't been created, see README.md, the API still starts
            log.error("Can't add the administrator user {}: {}", username, e.getMessage());
        }
    }

    private void addAdmin() {
        List<String> roles = accessControl.roles().stream().sorted(Comparator.comparing(Role::getId))
                .map(Role::getName).toList();
        Map<String, Object> scopes = new LinkedHashMap<>();
        for (Scope scope : accessControl.scopes()) {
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
                log.info("Set the administrator user {}'s password to VOTERS_ADMIN_PASSWORD, signing it out everywhere",
                        username);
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
            log.info("Added the administrator user {} with the password VOTERS_ADMIN_PASSWORD", username);
        }
        User admin = new User();
        admin.setUsername(username);
        admin.setPassword(passwordEncoder.encode(adminPassword));
        admin.setContext(context);
        userRepository.save(admin);
    }
}
