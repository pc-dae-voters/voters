package dae.pc.simulator.security;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import dae.pc.simulator.ApiException;
import dae.pc.simulator.SimProperties;

/**
 * Asks voters-api's GET /api/auth/me who a token belongs to, and caches the answer, so a token that's revoked or a
 * role that's removed stops working within the cache time, 30 seconds by default.
 */
@Component
public class VotersApiAuth implements VotersAuth {

    private record Entry(Optional<VotersUser> user, Instant expires) {}

    private static final int MAX_ENTRIES = 10_000;

    private final RestClient client;
    private final SimProperties properties;
    private final Clock clock;
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    @Autowired
    public VotersApiAuth(RestClient.Builder builder, SimProperties properties) {
        this(builder.baseUrl(properties.votersApiUrl()).build(), properties, Clock.systemUTC());
    }

    VotersApiAuth(RestClient client, SimProperties properties, Clock clock) {
        this.client = client;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public Optional<VotersUser> user(String token) {
        Instant now = clock.instant();
        Entry cached = cache.get(token);
        if (cached != null && cached.expires().isAfter(now)) {
            return cached.user();
        }
        Optional<VotersUser> user = fetch(token);
        if (cache.size() >= MAX_ENTRIES) {
            cache.entrySet().removeIf(e -> !e.getValue().expires().isAfter(now));
            if (cache.size() >= MAX_ENTRIES) {
                cache.clear();
            }
        }
        cache.put(token, new Entry(user, now.plus(properties.authCache())));
        return user;
    }

    private Optional<VotersUser> fetch(String token) {
        try {
            return Optional.ofNullable(client.get().uri("/api/auth/me")
                    .header("Authorization", "Bearer " + token)
                    .retrieve()
                    .body(VotersUser.class));
        } catch (RestClientResponseException e) {
            HttpStatusCode status = e.getStatusCode();
            if (status.value() == 401 || status.value() == 403) {
                return Optional.empty();
            }
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "voters-api couldn't sign you in: " + status.value());
        } catch (RestClientException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "voters-api isn't available to sign you in");
        }
    }
}
