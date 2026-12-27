package dae.pc.simulator.config;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationPredicate;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.observation.ClientRequestObservationContext;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.scheduling.support.ScheduledTaskObservationContext;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;

/** Which observations are traced: requests other than the probes and metrics, and everything inside a trace. */
class TracingConfigTest {

    private boolean inTrace;
    private final ObservationPredicate predicate = TracingConfig.predicate(() -> inTrace);

    private boolean traced(Observation.Context context) {
        return predicate.test("test", context);
    }

    private static ServerRequestObservationContext request(String path) {
        return new ServerRequestObservationContext(new MockHttpServletRequest("GET", path), new MockHttpServletResponse());
    }

    @Test
    void tracesRequestsButNotTheProbesOrMetrics() {
        assertThat(traced(request("/api/citizens"))).isTrue();
        assertThat(traced(request("/actuator/health/liveness"))).isFalse();
        assertThat(traced(request("/actuator/prometheus"))).isFalse();
    }

    @Test
    void tracesCallsToOtherServicesAndScheduledTasks() {
        assertThat(traced(new ClientRequestObservationContext(
                new MockClientHttpRequest(HttpMethod.GET, URI.create("http://voters-api:8080/api/auth/me"))))).isTrue();
        assertThat(traced(new ScheduledTaskObservationContext(this, TracingConfigTest.class.getMethods()[0]))).isTrue();
    }

    @Test
    void tracesQueriesOnlyInsideATrace() {
        // e.g. a JDBC query the metrics run, in a probe's request, which isn't traced
        assertThat(traced(new Observation.Context())).isFalse();
        inTrace = true;
        assertThat(traced(new Observation.Context())).isTrue();
    }
}
