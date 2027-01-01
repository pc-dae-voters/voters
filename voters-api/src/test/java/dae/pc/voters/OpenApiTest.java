package dae.pc.voters;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dae.pc.voters.service.StatisticsService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The OpenAPI spec, /v3/api-docs, which the MCP server's tools are generated from, is served, and documents the
 * aggregate statistics' parameters, with their enums. springdoc 2.6 failed with Spring Boot 3.4, 500 Internal Server
 * Error. No database is needed, as in TracingTest.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/none",
        "spring.datasource.hikari.connection-timeout=250",
        "spring.datasource.hikari.initialization-fail-timeout=-1",
        "spring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false",
        "voters.security.jwt-secret=a-test-signing-key-of-at-least-32-bytes",
        "voters.security.bootstrap-retry=PT1H"})
class OpenApiTest {

    @LocalServerPort
    int port;

    @MockitoBean
    StatisticsService statisticsService;

    @Test
    void theSpecDocumentsTheAggregateStatistics() throws Exception {
        String body = RestClient.create("http://127.0.0.1:" + port).get().uri("/v3/api-docs").retrieve().body(String.class);
        JsonNode paths = new ObjectMapper().readTree(body).path("paths");
        for (String path : List.of("/api/statistics/citizens", "/api/statistics/voters", "/api/statistics/changes")) {
            JsonNode get = paths.path(path).path("get");
            assertThat(get.path("description").asText()).as(path).contains("403 Forbidden");
            for (JsonNode parameter : get.path("parameters")) {
                assertThat(parameter.path("description").asText()).as(path + " " + parameter.path("name")).isNotBlank();
            }
        }
        JsonNode groupBy = parameter(paths.path("/api/statistics/citizens").path("get"), "groupBy");
        assertThat(enumValues(groupBy.path("schema").path("items").path("enum")))
                .containsExactly("CONSTITUENCY", "NATION", "AGE_BAND", "SEX", "CITIZEN_STATUS", "VOTER_STATUS");
        JsonNode sort = parameter(paths.path("/api/statistics/changes").path("get"), "sort");
        assertThat(enumValues(sort.path("schema").path("enum"))).contains("NET_VOTER_CHANGE_ASC");
    }

    private static JsonNode parameter(JsonNode operation, String name) {
        for (JsonNode parameter : operation.path("parameters")) {
            if (parameter.path("name").asText().equals(name)) {
                return parameter;
            }
        }
        throw new AssertionError("No parameter " + name);
    }

    private static List<String> enumValues(JsonNode values) {
        List<String> list = new ArrayList<>();
        values.forEach(v -> list.add(v.asText()));
        return list;
    }
}
