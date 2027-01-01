package dae.pc.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.client.RestClient;

/**
 * sim-api publishes its OpenAPI spec at /v3/api-docs, as voters-api does, without a token, so voters-mcp's tool
 * schemas can be checked against it. No database is needed.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/none",
        "spring.datasource.hikari.connection-timeout=250",
        "spring.datasource.hikari.initialization-fail-timeout=-1"})
class ApiDocsTest {

    @LocalServerPort
    private int port;

    @Autowired
    private RestClient.Builder builder;

    @Test
    void publishesTheSimulatorsOpenApiSpec() {
        String spec = builder.build().get().uri("http://localhost:" + port + "/v3/api-docs").retrieve().body(String.class);
        assertThat(spec).contains("\"openapi\"", "/api/simulator/clock", "/api/simulator/events",
                "/api/simulator/elections/{id}/forecast", "/api/simulator/elections/{id}/projection");
    }
}
