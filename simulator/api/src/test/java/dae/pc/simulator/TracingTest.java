package dae.pc.simulator;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * With TRACING_ENABLED, a request continues its caller's trace, passes it on to voters-api, and its spans are sent with
 * OTLP to OTEL_EXPORTER_OTLP_ENDPOINT, here a stand-in collector, while the probes aren't traced. No database is
 * needed.
 */
@AutoConfigureObservability
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/none",
        "spring.datasource.hikari.connection-timeout=250",
        "spring.datasource.hikari.initialization-fail-timeout=-1"})
class TracingTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

    /** The OTLP requests' paths and bodies, and the traceparent headers voters-api got. */
    private static final List<String> exportPaths = new CopyOnWriteArrayList<>();
    private static final List<byte[]> exports = new CopyOnWriteArrayList<>();
    private static final List<String> traceparents = new CopyOnWriteArrayList<>();

    private static final HttpServer collector = server(exchange -> {
        exportPaths.add(exchange.getRequestURI().getPath());
        exports.add(exchange.getRequestBody().readAllBytes());
        exchange.sendResponseHeaders(200, -1);
        exchange.close();
    });

    /** voters-api, which refuses every token. */
    private static final HttpServer votersApi = server(exchange -> {
        String traceparent = exchange.getRequestHeaders().getFirst("traceparent");
        traceparents.add(traceparent == null ? "" : traceparent);
        exchange.sendResponseHeaders(401, -1);
        exchange.close();
    });

    private static HttpServer server(com.sun.net.httpserver.HttpHandler handler) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", handler);
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void tracing(DynamicPropertyRegistry registry) {
        registry.add("TRACING_ENABLED", () -> "true");
        registry.add("OTEL_EXPORTER_OTLP_ENDPOINT", () -> "http://127.0.0.1:" + collector.getAddress().getPort());
        registry.add("simulator.voters-api-url", () -> "http://127.0.0.1:" + votersApi.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        collector.stop(0);
        votersApi.stop(0);
    }

    @LocalServerPort
    private int port;

    @LocalManagementPort
    private int managementPort;

    @Autowired
    private RestClient.Builder builder;

    private static boolean contains(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static byte[] exported() {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        exports.forEach(all::writeBytes);
        return all.toByteArray();
    }

    @Test
    void continuesTheCallersTraceAndSendsItsSpans() throws InterruptedException {
        int probe = RestClient.create().get().uri("http://localhost:" + managementPort + "/actuator/health/liveness")
                .exchange((request, response) -> response.getStatusCode().value());
        assertThat(probe).isEqualTo(200);

        int status = RestClient.create().get().uri("http://localhost:" + port + "/api/simulator/clock")
                .header("Authorization", "Bearer not-a-token")
                .header("traceparent", "00-" + TRACE_ID + "-00f067aa0ba902b7-01")
                .exchange((request, response) -> response.getStatusCode().value());
        assertThat(status).isEqualTo(401);

        // voters-api got the caller's trace, with sim-api's span as the parent
        assertThat(traceparents).hasSize(1);
        assertThat(traceparents.get(0)).startsWith("00-" + TRACE_ID + "-").doesNotContain("00f067aa0ba902b7");

        // The spans are sent in batches, every few seconds
        byte[] traceId = HexFormat.of().parseHex(TRACE_ID);
        Instant deadline = Instant.now().plus(Duration.ofSeconds(30));
        while (!contains(exported(), traceId) && Instant.now().isBefore(deadline)) {
            Thread.sleep(200);
        }
        byte[] sent = exported();
        assertThat(exportPaths).isNotEmpty().allMatch("/v1/traces"::equals);
        assertThat(contains(sent, traceId)).as("the caller's trace was sent").isTrue();
        assertThat(contains(sent, "sim-api".getBytes(StandardCharsets.UTF_8))).as("the service name").isTrue();
        assertThat(contains(sent, "/actuator".getBytes(StandardCharsets.UTF_8))).as("a probe was traced").isFalse();
    }
}
