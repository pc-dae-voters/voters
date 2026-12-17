package dae.pc.voters.security;

import dae.pc.voters.dto.CurrentUserDto;
import dae.pc.voters.dto.TokenDto;
import dae.pc.voters.entity.User;
import dae.pc.voters.metrics.VotersMetrics;
import dae.pc.voters.repository.UserRepository;
import dae.pc.voters.service.BadRequestException;
import dae.pc.voters.service.Names;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.UUID;

/**
 * Signs users in, issuing tokens, changes their passwords and signs them out.
 */
@Service
@Transactional
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final TokenAuthenticationConverter converter;
    private final AccessControl accessControl;
    private final AdminBootstrap adminBootstrap;
    private final VotersMetrics metrics;
    // Compared with when the username doesn't exist, so signing in takes as long as for a wrong password
    private final String unknownUserHash;

    public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder, TokenService tokenService,
                       TokenAuthenticationConverter converter, AccessControl accessControl,
                       AdminBootstrap adminBootstrap, VotersMetrics metrics) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.converter = converter;
        this.accessControl = accessControl;
        this.adminBootstrap = adminBootstrap;
        this.metrics = metrics;
        this.unknownUserHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    /**
     * A token for the user, a BadCredentialsException if the username or password is wrong. A password hashed with a
     * lower cost than the API's, e.g. by sync_citizen_users, is rehashed.
     */
    public TokenDto login(String username, String password, Integer expiresInHours) {
        User user = userRepository.findByUsername(username.trim()).orElse(null);
        if (user == null) {
            passwordEncoder.matches(password, unknownUserHash);
            metrics.login(VotersMetrics.Login.UNKNOWN_USER);
            throw new BadCredentialsException("The username or password is wrong");
        }
        if (!passwordEncoder.matches(password, user.getPassword())) {
            metrics.login(VotersMetrics.Login.BAD_PASSWORD);
            throw new BadCredentialsException("The username or password is wrong");
        }
        metrics.login(VotersMetrics.Login.SUCCESS);
        if (passwordEncoder.upgradeEncoding(user.getPassword())) {
            user.setPassword(passwordEncoder.encode(password));
        }
        return token(user, expiresInHours != null ? Duration.ofHours(expiresInHours) : null);
    }

    @Transactional(readOnly = true)
    public CurrentUserDto currentUser() {
        return toDto(find(AccessControl.requireUser()));
    }

    /**
     * Changes the signed in user's password, which revokes their other tokens, and returns a new token.
     */
    public TokenDto changePassword(String currentPassword, String newPassword) {
        User user = find(AccessControl.requireUser());
        if (adminBootstrap.isPasswordManaged(user)) {
            throw new BadRequestException("This user's password is set by VOTERS_ADMIN_PASSWORD, change it there");
        }
        if (!passwordEncoder.matches(currentPassword, user.getPassword())) {
            throw new BadRequestException("The current password is wrong");
        }
        if (currentPassword.equals(newPassword)) {
            throw new BadRequestException("The new password must be different");
        }
        user.setPassword(passwordEncoder.encode(newPassword));
        user.setTokenVersion(user.getTokenVersion() + 1);
        return token(user, null);
    }

    /**
     * Revokes all the signed in user's tokens, signing them out everywhere.
     */
    public void logout() {
        User user = find(AccessControl.requireUser());
        user.setTokenVersion(user.getTokenVersion() + 1);
    }

    private User find(VoterPrincipal principal) {
        return userRepository.findById(principal.userId())
                .orElseThrow(() -> new BadCredentialsException("The user no longer exists"));
    }

    private TokenDto token(User user, Duration ttl) {
        TokenService.IssuedToken token = tokenService.issue(user, ttl);
        return new TokenDto(token.token(), "Bearer", token.expiresAt(), toDto(user));
    }

    private CurrentUserDto toDto(User user) {
        VoterPrincipal principal = converter.principal(user);
        return new CurrentUserDto(user.getId(), user.getUsername(), principal.citizenId(),
                user.getCitizen() != null ? Names.of(user.getCitizen()) : user.getUsername(),
                user.getContext(), accessControl.permissions(principal));
    }
}
