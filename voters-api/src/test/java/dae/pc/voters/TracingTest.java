package dae.pc.voters;

import dae.pc.voters.service.StatisticsService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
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
 * With TRACING_ENABLED, a request continues its caller's trace, e.g. a simulated voter's from sim-worker, and its spans
 * are sent with OTLP to OTEL_EXPORTER_OTLP_ENDPOINT, here a stand-in collector, while the probes aren't traced. No
 * database is needed: Hibernate starts without reading the database's metadata, the tokens' key is given, and the
 * request is refused before it reaches the database. StatisticsService, which reads the database when it starts, is a
 * mock.
 */
@AutoConfigureObservability
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/none",
        "spring.datasource.hikari.connection-timeout=250",
        "spring.datasource.hikari.initialization-fail-timeout=-1",
        "spring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false",
        "voters.security.jwt-secret=a-test-signing-key-of-at-least-32-bytes",
        "voters.security.bootstrap-retry=PT1H"})
class TracingTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String REQUEST_ID = "test-request-1";
    private static final String CORRELATION_ID = "test-correlation-1";

    /** The OTLP requests' paths and bodies. */
    private static final List<String> exportPaths = new CopyOnWriteArrayList<>();
    private static final List<byte[]> exports = new CopyOnWriteArrayList<>();

    private static final HttpServer collector = server(exchange -> {
        exportPaths.add(exchange.getRequestURI().getPath());
        exports.add(exchange.getRequestBody().readAllBytes());
        exchange.sendResponseHeaders(200, -1);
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
    }

    @AfterAll
    static void stop() {
        collector.stop(0);
    }

    /** Reads the database when it starts. */
    @MockitoBean
    private StatisticsService statistics;

    @LocalServerPort
    private int port;

    @LocalManagementPort
    private int managementPort;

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

        org.springframework.http.HttpHeaders headers = RestClient.create().get()
                .uri("http://localhost:" + port + "/api/citizens")
                .header("Authorization", "Bearer not-a-token")
                .header("traceparent", "00-" + TRACE_ID + "-00f067aa0ba902b7-01")
                .header("X-Request-ID", REQUEST_ID)
                .header("X-Correlation-ID", CORRELATION_ID)
                .exchange((request, response) -> {
                    assertThat(response.getStatusCode().value()).isEqualTo(401);
                    return response.getHeaders();
                });
        // A request refused by Spring Security still returns the caller's ids
        assertThat(headers.getFirst("X-Request-ID")).isEqualTo(REQUEST_ID);
        assertThat(headers.getFirst("X-Correlation-ID")).isEqualTo(CORRELATION_ID);

        // The spans are sent in batches, every few seconds
        byte[] traceId = HexFormat.of().parseHex(TRACE_ID);
        Instant deadline = Instant.now().plus(Duration.ofSeconds(30));
        while (!contains(exported(), traceId) && Instant.now().isBefore(deadline)) {
            Thread.sleep(200);
        }
        byte[] sent = exported();
        assertThat(exportPaths).isNotEmpty().allMatch("/v1/traces"::equals);
        assertThat(contains(sent, traceId)).as("the caller's trace was sent").isTrue();
        assertThat(contains(sent, "voters-api".getBytes(StandardCharsets.UTF_8))).as("the service name").isTrue();
        assertThat(contains(sent, REQUEST_ID.getBytes(StandardCharsets.UTF_8))).as("the request id attribute").isTrue();
        assertThat(contains(sent, CORRELATION_ID.getBytes(StandardCharsets.UTF_8))).as("the correlation id attribute")
                .isTrue();
        assertThat(contains(sent, "/actuator".getBytes(StandardCharsets.UTF_8))).as("a probe was traced").isFalse();
    }
}
