package dae.pc.simulator;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where voters-api and sim-manager are, and how long a signed in user is cached for.
 */
@ConfigurationProperties(prefix = "simulator")
public record SimProperties(String votersApiUrl, String managerUrl, Duration authCache) {

    public SimProperties {
        if (authCache == null) {
            authCache = Duration.ofSeconds(30);
        }
    }
}
