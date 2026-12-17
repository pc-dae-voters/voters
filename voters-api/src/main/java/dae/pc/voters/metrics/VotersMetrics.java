package dae.pc.voters.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.Locale;

/**
 * The voters API's own metrics, served with Spring Boot's, e.g. http_server_requests_seconds, at /actuator/prometheus
 * on the management port. Their tags are only ever from small fixed sets, e.g. a resource's name or an outcome, never
 * a citizen's, user's, constituency's or election's id, so the number of series stays small.
 */
@Component
public class VotersMetrics {

    /** How a sign in ended. */
    public enum Login { SUCCESS, BAD_PASSWORD, UNKNOWN_USER }

    /** Why a vote was refused. */
    public enum VoteRefused { POLLS_CLOSED, NOT_ELIGIBLE, ALREADY_VOTED, NOT_A_CANDIDATE }

    private final MeterRegistry registry;
    private final Counter votesCast;
    private final Timer userSync;

    public VotersMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.votesCast = Counter.builder("voters.votes.cast")
                .description("Votes cast, the ballot paper and vote committed").register(registry);
        this.userSync = Timer.builder("voters.user.sync")
                .description("How long syncing every citizen's user took, sync_citizen_users").register(registry);
    }

    public void login(Login outcome) {
        Counter.builder("voters.auth.logins").description("Sign ins, by outcome")
                .tag("outcome", tag(outcome)).register(registry).increment();
    }

    /**
     * A bearer token the API refused, e.g. expired, revoked, or signed with another key.
     */
    public void tokenRejected(String reason) {
        Counter.builder("voters.auth.tokens.rejected").description("Bearer tokens refused, by reason")
                .tag("reason", reason).register(registry).increment();
    }

    /**
     * An operation the access control refused, 403 Forbidden.
     */
    public void accessDenied(String resource, Enum<?> operation) {
        Counter.builder("voters.access.denied").description("Operations refused by the access control, by resource and operation")
                .tag("resource", resource).tag("operation", tag(operation)).register(registry).increment();
    }

    /**
     * A record created, changed or deleted, e.g. a birth or a death, or a voter's move.
     */
    public void recordChanged(String resource, Enum<?> operation) {
        Counter.builder("voters.records.changed").description("Records created, changed or deleted, by resource and operation")
                .tag("resource", resource).tag("operation", tag(operation)).register(registry).increment();
    }

    /**
     * A vote cast, counted when its transaction commits.
     */
    public void voteCast() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    votesCast.increment();
                }
            });
        } else {
            votesCast.increment();
        }
    }

    public void voteRefused(VoteRefused reason) {
        Counter.builder("voters.votes.refused").description("Votes refused, by reason")
                .tag("reason", tag(reason)).register(registry).increment();
    }

    /**
     * A run of the daily sync of every citizen's user, with the users it added and removed, or that it failed.
     */
    public void userSync(Duration took, long added, long removed, boolean failed) {
        userSync.record(took);
        Counter.builder("voters.user.sync.users").description("Citizens' users added or removed by the sync")
                .tag("action", "added").register(registry).increment(added);
        Counter.builder("voters.user.sync.users").description("Citizens' users added or removed by the sync")
                .tag("action", "removed").register(registry).increment(removed);
        if (failed) {
            Counter.builder("voters.user.sync.failures").description("Syncs of the citizens' users that failed")
                    .register(registry).increment();
        }
    }

    private static String tag(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
