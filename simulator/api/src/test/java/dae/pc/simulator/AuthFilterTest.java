package dae.pc.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.fasterxml.jackson.databind.ObjectMapper;

import dae.pc.simulator.security.AuthFilter;
import dae.pc.simulator.security.VotersUser;

class AuthFilterTest {

    private static final VotersUser READER = new VotersUser(1, "reader", "Reader", null, Map.of("simulator", List.of("READ")));
    private static final VotersUser ADMIN = new VotersUser(2, "admin", "Admin", null, Map.of("simulator", List.of("READ", "UPDATE")));
    private static final VotersUser CITIZEN = new VotersUser(3, "1215", "Citizen", 1215, Map.of("voters", List.of("READ")));

    private final AuthFilter filter = new AuthFilter(token -> switch (token) {
        case "reader" -> Optional.of(READER);
        case "admin" -> Optional.of(ADMIN);
        case "citizen" -> Optional.of(CITIZEN);
        default -> Optional.empty();
    }, new ObjectMapper());

    private record Result(int status, boolean passed) {}

    private Result call(String method, String path, String token) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        if (token != null) {
            request.addHeader("Authorization", "Bearer " + token);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        return new Result(response.getStatus(), chain.getRequest() != null);
    }

    @Test
    void needsAToken() throws Exception {
        assertThat(call("GET", "/api/simulator/clock", null)).isEqualTo(new Result(401, false));
        assertThat(call("GET", "/api/simulator/clock", "expired")).isEqualTo(new Result(401, false));
    }

    @Test
    void aRefusalHasTheRequestId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/simulator/clock");
        request.setAttribute("requestId", "req-1");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        Map<?, ?> problem = new ObjectMapper().readValue(response.getContentAsByteArray(), Map.class);
        assertThat(problem.get("status")).isEqualTo(401);
        assertThat(problem.get("requestId")).isEqualTo("req-1");
    }

    @Test
    void readingNeedsRead() throws Exception {
        assertThat(call("GET", "/api/simulator/clock", "reader")).isEqualTo(new Result(200, true));
        assertThat(call("GET", "/api/simulator/clock", "citizen")).isEqualTo(new Result(403, false));
    }

    @Test
    void changingNeedsUpdate() throws Exception {
        assertThat(call("PUT", "/api/simulator/clock/rate", "reader")).isEqualTo(new Result(403, false));
        assertThat(call("PUT", "/api/simulator/clock/rate", "admin")).isEqualTo(new Result(200, true));
        assertThat(call("POST", "/api/simulator/projection", "admin")).isEqualTo(new Result(200, true));
    }

    @Test
    void theUiAndHealthAreOpen() throws Exception {
        assertThat(call("GET", "/simulator/index.html", null)).isEqualTo(new Result(200, true));
        assertThat(call("GET", "/actuator/health", null)).isEqualTo(new Result(200, true));
    }
}
