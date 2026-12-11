package dae.pc.voters.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

/**
 * The virtual clock, db/sim-clock.sql's sim_clock row, which the API uses instead of the real time, e.g.
 * LocalDate.now(simClock). The virtual time is calculated from the clock's anchor, anchor_sim + (real now -
 * anchor_real) * effective_rate, read from the database at most every 5 seconds, so it advances smoothly in between. It
 * is the real time if the table doesn't exist, e.g. on a database loaded before the clock was added. Token expiry and
 * signing keys stay on real time.
 */
@Component
public class SimClock extends Clock {

    /** The virtual time is UK local time. */
    public static final ZoneId ZONE = ZoneId.of("Europe/London");

    private static final Duration CACHE_TTL = Duration.ofSeconds(5);

    /** The clock's settings, as read from sim_clock. */
    public record State(Instant anchorReal, LocalDateTime anchorSim, double rate, double effectiveRate, boolean paused,
                        LocalDate processedDate) {

        /** The virtual time at the real time. */
        public LocalDateTime at(Instant real) {
            if (paused) {
                return anchorSim;
            }
            long realNanos = Duration.between(anchorReal, real).toNanos();
            return anchorSim.plusNanos((long) (realNanos * effectiveRate));
        }
    }

    private final JdbcTemplate jdbc;
    private final Clock real;
    private volatile State state;
    private volatile Instant loaded = Instant.EPOCH;

    @Autowired
    public SimClock(JdbcTemplate jdbc) {
        this(jdbc, Clock.systemUTC());
    }

    SimClock(JdbcTemplate jdbc, Clock real) {
        this.jdbc = jdbc;
        this.real = real;
    }

    /** The clock's settings, null if there is no virtual clock. */
    public State state() {
        Instant now = real.instant();
        if (loaded.plus(CACHE_TTL).isBefore(now)) {
            state = read();
            loaded = now;
        }
        return state;
    }

    private State read() {
        try {
            List<State> rows = jdbc.query("SELECT anchor_real, anchor_sim, rate, effective_rate, paused, processed_date "
                            + "FROM sim_clock WHERE id = 1",
                    (rs, i) -> new State(rs.getTimestamp(1).toInstant(), rs.getTimestamp(2).toLocalDateTime(),
                            rs.getBigDecimal(3).doubleValue(), rs.getBigDecimal(4).doubleValue(), rs.getBoolean(5),
                            rs.getDate(6) != null ? rs.getDate(6).toLocalDate() : null));
            return rows.isEmpty() ? null : rows.getFirst();
        } catch (RuntimeException e) {
            // No sim_clock table yet
            return null;
        }
    }

    /** The virtual time, UK local time. */
    public LocalDateTime now() {
        State s = state();
        return s != null ? s.at(real.instant()) : LocalDateTime.ofInstant(real.instant(), ZONE);
    }

    /** The virtual date. */
    public LocalDate today() {
        return now().toLocalDate();
    }

    @Override
    public ZoneId getZone() {
        return ZONE;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        throw new UnsupportedOperationException("The virtual clock is in UK time");
    }

    @Override
    public Instant instant() {
        return now().atZone(ZONE).toInstant();
    }

    /** Makes the next read go to the database, e.g. after changing the clock. */
    public void refresh() {
        loaded = Instant.EPOCH;
    }
}
