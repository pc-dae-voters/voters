package dae.pc.simulator.service;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.function.ToDoubleFunction;

/**
 * The virtual clock's gauges, so a dashboard can show simulated time against real time: sim_clock_time_seconds, the
 * simulated time in seconds since the epoch, sim_clock_rate and sim_clock_effective_rate, simulated seconds a real
 * second, sim_clock_paused, and sim_clock_lag_days, the days the workers' daily tasks are behind the clock. The
 * sim_clock row is read when the metrics are scraped, at most every few seconds, and the gauges are NaN, a gap, if it
 * can't be read.
 */
@Component
public class ClockMetrics implements MeterBinder {

    private static final Logger log = LoggerFactory.getLogger(ClockMetrics.class);
    static final Duration MAX_AGE = Duration.ofSeconds(5);

    private final JdbcTemplate jdbc;
    private final Clock clock = Clock.systemUTC();
    private Map<String, Object> row;
    private Instant read = Instant.MIN;

    public ClockMetrics(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        gauge(registry, "sim.clock.time", "The simulated time, in seconds since the epoch", "seconds", "time");
        gauge(registry, "sim.clock.rate", "The clock's rate, simulated seconds a real second", null, "rate");
        gauge(registry, "sim.clock.effective.rate",
                "The clock's rate after the polling-day cap, simulated seconds a real second", null, "effective_rate");
        gauge(registry, "sim.clock.paused", "1 if the clock is paused, otherwise 0", null, "paused");
        gauge(registry, "sim.clock.lag", "Simulated days the workers' daily tasks are behind the clock", "days", "lag_days");
    }

    private void gauge(MeterRegistry registry, String name, String description, String unit, String column) {
        ToDoubleFunction<ClockMetrics> value = m -> m.value(column);
        Gauge.builder(name, this, value).description(description).baseUnit(unit).register(registry);
    }

    /**
     * The column's value in the sim_clock row, read again if it's older than MAX_AGE, NaN if it can't be read.
     */
    synchronized double value(String column) {
        Instant now = clock.instant();
        if (row == null || Duration.between(read, now).compareTo(MAX_AGE) > 0) {
            read = now;
            try {
                row = jdbc.queryForMap("""
                        SELECT extract(epoch FROM sim_now())::float8 AS time, rate::float8 AS rate,
                               effective_rate::float8 AS effective_rate, CASE WHEN paused THEN 1 ELSE 0 END AS paused,
                               sim_today() - processed_date AS lag_days
                        FROM sim_clock WHERE id = 1""");
            } catch (RuntimeException e) {
                log.debug("Can't read the clock for its metrics: {}", e.getMessage());
                row = Map.of();
            }
        }
        return row.get(column) instanceof Number n ? n.doubleValue() : Double.NaN;
    }
}
