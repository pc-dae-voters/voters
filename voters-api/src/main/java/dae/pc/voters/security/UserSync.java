package dae.pc.voters.security;

import dae.pc.voters.metrics.VotersMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;

/**
 * Keeps the citizens' users in step with the citizens, using db/users.sql's sync_citizen_users function: adds a user
 * for each living citizen aged 18 or over, with the password password-&lt;citizen id&gt;, and removes the users of
 * citizens who have died. Run for a citizen when their record or birth record changes, and daily for citizens who
 * have turned 18.
 */
@Component
public class UserSync {

    private static final Logger log = LoggerFactory.getLogger(UserSync.class);

    private final JdbcTemplate jdbc;
    private final int rounds;
    private final VotersMetrics metrics;

    public UserSync(JdbcTemplate jdbc, @Value("${voters.security.initial-password-rounds:4}") int rounds,
                    VotersMetrics metrics) {
        this.jdbc = jdbc;
        this.rounds = rounds;
        this.metrics = metrics;
    }

    /**
     * Adds or removes the citizen's user, in the caller's transaction.
     */
    public void sync(Integer citizenId) {
        if (citizenId != null) {
            jdbc.queryForMap("SELECT added, removed FROM sync_citizen_users(?, ?)", rounds, citizenId);
        }
    }

    @Scheduled(cron = "${voters.security.user-sync-cron:0 30 2 * * *}")
    public void syncAll() {
        long start = System.nanoTime();
        try {
            Map<String, Object> result = jdbc.queryForMap("SELECT added, removed FROM sync_citizen_users(?)", rounds);
            log.info("Synced the citizens' users, added {} and removed {}", result.get("added"), result.get("removed"));
            metrics.userSync(Duration.ofNanos(System.nanoTime() - start), count(result.get("added")),
                    count(result.get("removed")), false);
        } catch (RuntimeException e) {
            log.error("Can't sync the citizens' users", e);
            metrics.userSync(Duration.ofNanos(System.nanoTime() - start), 0, 0, true);
        }
    }

    private static long count(Object value) {
        return value instanceof Number n ? n.longValue() : 0;
    }
}
