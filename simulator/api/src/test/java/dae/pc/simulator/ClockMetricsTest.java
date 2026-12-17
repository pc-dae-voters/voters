package dae.pc.simulator;

import dae.pc.simulator.service.ClockMetrics;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The clock's gauges as /actuator/prometheus serves them.
 */
class ClockMetricsTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);

    @Test
    void servesTheClock() {
        when(jdbc.queryForMap(anyString())).thenReturn(Map.of("time", 1.8e9, "rate", 1440.0, "effective_rate", 24.0,
                "paused", 0, "lag_days", 2));
        new ClockMetrics(jdbc).bindTo(registry);
        assertThat(registry.scrape()).contains(
                "sim_clock_time_seconds 1.8E9",
                "sim_clock_rate 1440.0",
                "sim_clock_effective_rate 24.0",
                "sim_clock_paused 0.0",
                "sim_clock_lag_days 2.0");
        // One read for all the gauges
        verify(jdbc, times(1)).queryForMap(anyString());
    }

    @Test
    void leavesAGapWhenTheDatabaseIsDown() {
        when(jdbc.queryForMap(anyString())).thenThrow(new DataAccessResourceFailureException("down"));
        new ClockMetrics(jdbc).bindTo(registry);
        assertThat(registry.scrape()).contains("sim_clock_rate NaN");
    }
}
