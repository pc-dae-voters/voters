package dae.pc.voters.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import dae.pc.voters.entity.AuthKey;
import dae.pc.voters.entity.User;
import dae.pc.voters.repository.AuthKeyRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/**
 * Issues and verifies the API's bearer tokens, JWTs signed with HMAC SHA-256. The token's subject is the username, its
 * uid claim the user's id and its ver claim the user's token version, see TokenAuthenticationConverter. The key is VOTERS_JWT_SECRET if it's set, otherwise the newest key in the auth_keys
 * table, which is added if there isn't one, so every replica uses the same key and tokens survive restarts.
 */
@Service
public class TokenService {

    private static final Logger log = LoggerFactory.getLogger(TokenService.class);
    private static final String ISSUER = "voters-api";

    private final AuthKeyRepository authKeyRepository;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final String configuredSecret;
    private final Duration defaultTtl;
    private final Duration maxTtl;
    private volatile SecretKey key;
    private volatile JwtEncoder encoder;
    private volatile JwtDecoder decoder;

    /**
     * A token and when it expires.
     */
    public record IssuedToken(String token, Instant expiresAt) {
    }

    public TokenService(AuthKeyRepository authKeyRepository, JdbcTemplate jdbc, PlatformTransactionManager transactionManager,
                        @Value("${voters.security.jwt-secret:}") String configuredSecret,
                        @Value("${voters.security.token-ttl:PT8H}") Duration defaultTtl,
                        @Value("${voters.security.max-token-ttl:P30D}") Duration maxTtl) {
        this.authKeyRepository = authKeyRepository;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
        this.configuredSecret = configuredSecret;
        this.defaultTtl = defaultTtl;
        this.maxTtl = maxTtl;
    }

    /**
     * A token for the user, valid for the requested time, or the default if null, up to the maximum.
     */
    public IssuedToken issue(User user, Duration requested) {
        Duration ttl = requested == null ? defaultTtl : requested.compareTo(maxTtl) > 0 ? maxTtl : requested;
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .subject(user.getUsername())
                .claim("uid", user.getId())
                .claim("ver", user.getTokenVersion())
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = encoder().encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new IssuedToken(token, now.plus(ttl));
    }

    /**
     * Verifies tokens' signature, expiry and issuer, the user is checked by TokenAuthenticationConverter.
     */
    public JwtDecoder decoder() {
        return token -> {
            if (decoder == null) {
                NimbusJwtDecoder nimbus = NimbusJwtDecoder.withSecretKey(key()).macAlgorithm(MacAlgorithm.HS256).build();
                nimbus.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
                decoder = nimbus;
            }
            return decoder.decode(token);
        };
    }

    private JwtEncoder encoder() {
        if (encoder == null) {
            encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key()));
        }
        return encoder;
    }

    private synchronized SecretKey key() {
        if (key == null) {
            key = new SecretKeySpec(configuredSecret.isBlank() ? storedSecret() : secretBytes(configuredSecret), "HmacSHA256");
        }
        return key;
    }

    /**
     * VOTERS_JWT_SECRET, base64 encoded or text, at least 32 bytes.
     */
    private static byte[] secretBytes(String secret) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(secret.trim());
        } catch (IllegalArgumentException e) {
            bytes = secret.getBytes(StandardCharsets.UTF_8);
        }
        if (bytes.length < 32) {
            throw new IllegalStateException("voters.security.jwt-secret, VOTERS_JWT_SECRET, must be at least 32 bytes");
        }
        return bytes;
    }

    /**
     * The newest key in auth_keys, adding one if there isn't one. The lock stops replicas that start together adding
     * a key each.
     */
    private byte[] storedSecret() {
        return transaction.execute(status -> {
            jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtext('voters-auth-keys'))", Object.class);
            return authKeyRepository.findFirstByOrderByIdDesc().map(AuthKey::getSecret).orElseGet(() -> {
                byte[] secret = new byte[32];
                new SecureRandom().nextBytes(secret);
                AuthKey authKey = new AuthKey();
                authKey.setSecret(secret);
                authKeyRepository.save(authKey);
                log.info("Added a key to auth_keys to sign the API's tokens");
                return secret;
            });
        });
    }
}
