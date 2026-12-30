package dae.pc.simulator.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * The calls to voters-api and sim-manager send the request's correlation id and a new request id each.
 */
class RequestIdClientConfigTest {

    @AfterEach
    void clear() {
        MDC.clear();
    }

    @Test
    void sendsTheCorrelationIdAndANewRequestId() {
        RestClient.Builder builder = RestClient.builder();
        new RequestIdClientConfig().requestIds().customize(builder);
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClient client = builder.baseUrl("http://sim-manager:8080").build();
        List<String> requestIds = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            server.expect(header("X-Correlation-ID", "corr-1"))
                    .andExpect(request -> requestIds.add(request.getHeaders().getFirst("X-Request-ID")))
                    .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        }
        server.expect(headerDoesNotExist("X-Correlation-ID"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        MDC.put("correlationId", "corr-1");
        client.get().uri("/internal/status").retrieve().toBodilessEntity();
        client.get().uri("/internal/status").retrieve().toBodilessEntity();
        MDC.clear();
        client.get().uri("/internal/status").retrieve().toBodilessEntity();
        server.verify();
        assertThat(requestIds).hasSize(2).allMatch(RequestIds::valid);
        assertThat(requestIds.get(0)).isNotEqualTo(requestIds.get(1));
    }
}
