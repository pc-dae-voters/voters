package dae.pc.voters.metrics;

import dae.pc.voters.security.Operation;
import dae.pc.voters.security.TokenAuthenticationConverter;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The metrics' names and labels as /actuator/prometheus serves them, which dashboards and alerts depend on.
 */
class VotersMetricsTest {

    private final PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    private final VotersMetrics metrics = new VotersMetrics(registry);

    @Test
    void servesTheMetricsInThePrometheusFormat() {
        metrics.login(VotersMetrics.Login.SUCCESS);
        metrics.login(VotersMetrics.Login.SUCCESS);
        metrics.login(VotersMetrics.Login.BAD_PASSWORD);
        metrics.tokenRejected("revoked");
        metrics.accessDenied("citizens", Operation.UPDATE);
        metrics.recordChanged("births", Operation.CREATE);
        metrics.voteRefused(VotersMetrics.VoteRefused.ALREADY_VOTED);
        metrics.voteCast();
        metrics.userSync(Duration.ofMillis(1500), 3, 1, false);

        assertThat(registry.scrape()).contains(
                "voters_auth_logins_total{outcome=\"success\"} 2.0",
                "voters_auth_logins_total{outcome=\"bad_password\"} 1.0",
                "voters_auth_tokens_rejected_total{reason=\"revoked\"} 1.0",
                "voters_access_denied_total{operation=\"update\",resource=\"citizens\"} 1.0",
                "voters_records_changed_total{operation=\"create\",resource=\"births\"} 1.0",
                "voters_votes_refused_total{reason=\"already_voted\"} 1.0",
                "voters_votes_cast_total 1.0",
                "voters_user_sync_seconds_count 1",
                "voters_user_sync_seconds_sum 1.5",
                "voters_user_sync_users_total{action=\"added\"} 3.0",
                "voters_user_sync_users_total{action=\"removed\"} 1.0");
    }

    @Test
    void countsAVoteWhenItsTransactionCommits() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            metrics.voteCast();
            assertThat(registry.get("voters.votes.cast").counter().count()).isZero();
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
            assertThat(registry.get("voters.votes.cast").counter().count()).isEqualTo(1);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void countsAFailedUserSync() {
        metrics.userSync(Duration.ofMillis(10), 0, 0, true);
        assertThat(registry.scrape()).contains("voters_user_sync_failures_total 1.0");
    }

    @Test
    void givesWhyATokenWasRefused() {
        assertThat(TokenAuthenticationConverter.rejectionReason("The token has been revoked, sign in again"))
                .isEqualTo("revoked");
        assertThat(TokenAuthenticationConverter.rejectionReason("The token's user no longer exists"))
                .isEqualTo("user_gone");
        assertThat(TokenAuthenticationConverter.rejectionReason("The token has no user")).isEqualTo("no_user");
        assertThat(TokenAuthenticationConverter.rejectionReason(
                "An error occurred while attempting to decode the Jwt: Jwt expired at 2026-12-17T10:00:00Z"))
                .isEqualTo("expired");
        assertThat(TokenAuthenticationConverter.rejectionReason("An error occurred while attempting to decode the Jwt: "
                + "Signed JWT rejected: Invalid signature")).isEqualTo("invalid");
        assertThat(TokenAuthenticationConverter.rejectionReason(null)).isEqualTo("invalid");
    }
}
