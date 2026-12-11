package dae.pc.voters.security;

import dae.pc.voters.config.SimClock;
import dae.pc.voters.entity.User;
import dae.pc.voters.repository.BirthRepository;
import dae.pc.voters.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;

/**
 * Turns a verified token into the signed in user, read from the users table on each request, so changes to their
 * roles take effect at once. The token is rejected if the user no longer exists, e.g. a citizen who has died, or it
 * was issued before they signed out everywhere or changed their password, which increment their token version.
 */
@Component
public class TokenAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private static final Logger log = LoggerFactory.getLogger(TokenAuthenticationConverter.class);

    private final UserRepository userRepository;
    private final BirthRepository birthRepository;
    private final AccessControl accessControl;
    private final TransactionTemplate transaction;
    private final SimClock clock;

    public TokenAuthenticationConverter(UserRepository userRepository, BirthRepository birthRepository,
                                        AccessControl accessControl, PlatformTransactionManager transactionManager,
                                        SimClock clock) {
        this.clock = clock;
        this.userRepository = userRepository;
        this.birthRepository = birthRepository;
        this.accessControl = accessControl;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setReadOnly(true);
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        Object uid = jwt.getClaim("uid");
        if (!(uid instanceof Number id)) {
            throw new InvalidBearerTokenException("The token has no user");
        }
        VoterPrincipal principal = transaction.execute(status -> {
            User user = userRepository.findById(id.intValue())
                    .filter(u -> u.getUsername().equals(jwt.getSubject()))
                    .orElseThrow(() -> new InvalidBearerTokenException("The token's user no longer exists"));
            if (!(jwt.getClaim("ver") instanceof Number version) || version.intValue() != user.getTokenVersion()) {
                throw new InvalidBearerTokenException("The token has been revoked, sign in again");
            }
            return principal(user);
        });
        return new VoterAuthentication(principal, jwt);
    }

    /**
     * The user, with their roles and the citizens whose records they can read as their own.
     */
    public VoterPrincipal principal(User user) {
        Integer citizenId = user.getCitizen() != null ? user.getCitizen().getId() : null;
        Set<Integer> family = new HashSet<>();
        if (citizenId != null) {
            family.add(citizenId);
            family.addAll(birthRepository.findChildIdsBornAfter(citizenId, clock.today().minusYears(18)));
        }
        Grants grants;
        try {
            grants = accessControl.parse(user.getContext());
        } catch (RuntimeException e) {
            log.warn("User {}'s context is not valid, ignoring their roles: {}", user.getUsername(), e.getMessage());
            grants = Grants.NONE;
        }
        return new VoterPrincipal(user.getId(), user.getUsername(), citizenId, family, grants);
    }
}
