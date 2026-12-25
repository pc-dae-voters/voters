package dae.pc.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import dae.pc.simulator.manager.ManagerClient;

/**
 * The retry of failed tasks through sim-manager's POST /internal/retry.
 */
class ManagerClientTest {

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final ManagerClient client = new ManagerClient(builder, new SimProperties(null, "http://sim-manager:8080", null));

    @Test
    void retryReturnsHowManyTasksTheManagerQueued() {
        server.expect(requestTo("http://sim-manager:8080/internal/retry")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"retried\":2}", MediaType.APPLICATION_JSON));
        assertThat(client.retry()).isEqualTo(2);
        server.verify();
    }

    @Test
    void retryFailsWhenTheManagerIsUnavailable() {
        server.expect(requestTo("http://sim-manager:8080/internal/retry"))
                .andRespond(withServerError());
        assertThatThrownBy(client::retry).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }
}
