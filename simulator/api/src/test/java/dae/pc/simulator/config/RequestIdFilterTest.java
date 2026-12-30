package dae.pc.simulator.config;

import jakarta.servlet.DispatcherType;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import io.micrometer.tracing.Tracer;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The request and correlation ids: taken from the caller if valid, otherwise new, in the MDC while the request runs,
 * in the response's headers and in the problem details.
 */
class RequestIdFilterTest {

    private static final String UUID = "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";

    private final RequestIdFilter filter =
            new RequestIdFilter(new StaticListableBeanFactory().getBeanProvider(Tracer.class));

    /** Runs the filter, returning the MDC while the request ran. */
    private Map<String, String> run(MockHttpServletRequest request, MockHttpServletResponse response) throws Exception {
        Map<String, String> mdc = new HashMap<>();
        filter.doFilter(request, response, new MockFilterChain(new jakarta.servlet.http.HttpServlet() {
        }, (req, res, chain) -> mdc.putAll(MDC.getCopyOfContextMap())));
        return mdc;
    }

    @Test
    void makesIdsWhenTheCallerSentNone() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/citizens");
        MockHttpServletResponse response = new MockHttpServletResponse();
        Map<String, String> mdc = run(request, response);

        String requestId = response.getHeader("X-Request-ID");
        assertThat(requestId).matches(UUID);
        assertThat(response.getHeader("X-Correlation-ID")).isEqualTo(requestId);
        assertThat(mdc).containsEntry("requestId", requestId).containsEntry("correlationId", requestId);
        assertThat(request.getAttribute("requestId")).isEqualTo(requestId);
        assertThat(MDC.get("requestId")).as("the MDC is cleared after the request").isNull();
        assertThat(MDC.get("correlationId")).isNull();
    }

    @Test
    void keepsTheCallersValidIds() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/ballot");
        request.addHeader("X-Request-ID", "req-1");
        request.addHeader("X-Correlation-ID", "corr-1");
        MockHttpServletResponse response = new MockHttpServletResponse();
        Map<String, String> mdc = run(request, response);

        assertThat(response.getHeader("X-Request-ID")).isEqualTo("req-1");
        assertThat(response.getHeader("X-Correlation-ID")).isEqualTo("corr-1");
        assertThat(mdc).containsEntry("requestId", "req-1").containsEntry("correlationId", "corr-1");
    }

    @Test
    void replacesInvalidIds() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/citizens");
        request.addHeader("X-Request-ID", "bad id\nlevel=ERROR");
        request.addHeader("X-Correlation-ID", "x".repeat(129));
        MockHttpServletResponse response = new MockHttpServletResponse();
        run(request, response);

        assertThat(response.getHeader("X-Request-ID")).matches(UUID);
        assertThat(response.getHeader("X-Correlation-ID")).isEqualTo(response.getHeader("X-Request-ID"));
    }

    @Test
    void anErrorDispatchKeepsTheRequestsIds() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/citizens");
        run(request, new MockHttpServletResponse());
        String requestId = (String) request.getAttribute("requestId");

        request.setDispatcherType(DispatcherType.ERROR);
        request.addHeader("X-Request-ID", "another");
        MockHttpServletResponse error = new MockHttpServletResponse();
        Map<String, String> mdc = run(request, error);
        assertThat(error.getHeader("X-Request-ID")).isEqualTo(requestId);
        assertThat(mdc).containsEntry("requestId", requestId);
    }

    @Test
    void validIds() {
        assertThat(RequestIds.valid(RequestIds.newId())).isTrue();
        assertThat(RequestIds.valid("abc-123_X.y:z")).isTrue();
        assertThat(RequestIds.valid("a".repeat(128))).isTrue();
        assertThat(RequestIds.valid("a".repeat(129))).isFalse();
        assertThat(RequestIds.valid("")).isFalse();
        assertThat(RequestIds.valid(null)).isFalse();
        assertThat(RequestIds.valid("a b")).isFalse();
        assertThat(RequestIds.valid("a\"b")).isFalse();
    }

    @Test
    void problemDetailsHaveTheRequestId() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/citizens/1");
        request.setAttribute("requestId", "req-1");
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "No such citizen");
        Object body = new RequestIdProblemAdvice().beforeBodyWrite(problem, null, null, null,
                new ServletServerHttpRequest(request), null);
        assertThat(body).isSameAs(problem);
        assertThat(problem.getProperties()).containsEntry("requestId", "req-1");

        Map<String, String> other = Map.of("a", "b");
        assertThat(new RequestIdProblemAdvice().beforeBodyWrite(other, null, null, null,
                new ServletServerHttpRequest(request), null)).isSameAs(other);
    }
}
