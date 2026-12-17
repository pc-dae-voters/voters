package dae.pc.simulator;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The metrics and health checks are served on the management port only, not on the port the Service and ingress
 * expose. No database is needed, the clock's gauges are NaN without one. Tests export no metrics unless
 * AutoConfigureObservability says so.
 */
@AutoConfigureObservability(tracing = false)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/none",
        "spring.datasource.hikari.connection-timeout=250",
        "spring.datasource.hikari.initialization-fail-timeout=-1"})
class ManagementPortTest {

    @LocalServerPort
    private int port;

    @LocalManagementPort
    private int managementPort;

    @Autowired
    private RestClient.Builder builder;

    private int status(int port, String path) {
        return builder.build().get().uri("http://localhost:" + port + path)
                .exchange((request, response) -> response.getStatusCode().value());
    }

    private String body(int port, String path) {
        return builder.build().get().uri("http://localhost:" + port + path).retrieve().body(String.class);
    }

    @Test
    void servesTheMetricsOnTheManagementPortOnly() {
        assertThat(managementPort).isNotEqualTo(port);
        assertThat(body(managementPort, "/actuator/prometheus"))
                .contains("sim_clock_rate{application=\"sim-api\"} NaN", "jvm_memory_used_bytes");
        assertThat(status(managementPort, "/actuator/health/liveness")).isEqualTo(200);
        assertThat(status(port, "/actuator/prometheus")).isEqualTo(404);
        assertThat(status(port, "/actuator/health")).isEqualTo(404);
    }
}
