package dae.pc.voters.metrics;

import dae.pc.voters.security.AdminBootstrap;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Gauges read when the metrics are scraped.
 */
@Configuration
public class MetricsConfig {

    /**
     * voters_admin_bootstrap_done, 0 until the administrator, and the simulator's user if its password is set, have
     * been added, e.g. while the database's tables don't exist yet.
     */
    @Bean
    public MeterBinder adminBootstrapMetric(AdminBootstrap bootstrap) {
        return registry -> Gauge.builder("voters.admin.bootstrap.done", bootstrap, b -> b.isDone() ? 1 : 0)
                .description("1 once the administrator and the simulator's users have been added, otherwise 0")
                .register(registry);
    }
}
