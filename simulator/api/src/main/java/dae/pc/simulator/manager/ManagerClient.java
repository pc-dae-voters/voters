package dae.pc.simulator.manager;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.databind.JsonNode;

import dae.pc.simulator.ApiException;
import dae.pc.simulator.SimProperties;

/**
 * Calls sim-manager's internal API, see go/internal/manager/api.go.
 */
@Component
public class ManagerClient {

    private static final Logger log = LoggerFactory.getLogger(ManagerClient.class);

    private final RestClient client;

    public ManagerClient(RestClient.Builder builder, SimProperties properties) {
        this.client = builder.baseUrl(properties.managerUrl()).build();
    }

    /** The manager's status: the clock, ranges and tasks. */
    public JsonNode status() {
        try {
            return client.get().uri("/internal/status").retrieve().body(JsonNode.class);
        } catch (RestClientException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "sim-manager isn't available");
        }
    }

    /** The manager's status, null if it isn't available. */
    public JsonNode statusOrNull() {
        try {
            return status();
        } catch (ApiException e) {
            return null;
        }
    }

    /** Asks the manager to read the settings again. The change is saved either way, the manager reads them each tick. */
    public void reload() {
        try {
            client.post().uri("/internal/reload").retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            log.warn("sim-manager didn't reload: {}", e.getMessage());
        }
    }

    /**
     * Gives the failed daily tasks of the days not yet processed their attempts again and runs them now, clearing a
     * processing stop, returning how many it queued.
     */
    public int retry() {
        try {
            JsonNode body = client.post().uri("/internal/retry").retrieve().body(JsonNode.class);
            return body != null ? body.path("retried").asInt() : 0;
        } catch (RestClientException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "sim-manager isn't available");
        }
    }

    /** Projects an election's seats from forecast settings. */
    public JsonNode projection(int electionId, JsonNode settings) {
        try {
            return client.post().uri(b -> b.path("/internal/projection").queryParam("electionId", electionId).build())
                    .contentType(MediaType.APPLICATION_JSON).body(settings).retrieve().body(JsonNode.class);
        } catch (RestClientResponseException e) {
            JsonNode body = e.getResponseBodyAs(JsonNode.class);
            String detail = body != null && body.hasNonNull("detail") ? body.get("detail").asText() : e.getStatusText();
            throw new ApiException(HttpStatus.valueOf(e.getStatusCode().value()), detail);
        } catch (RestClientException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "sim-manager isn't available");
        }
    }
}
