package dae.pc.simulator.config;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

import static dae.pc.simulator.config.RequestIds.CORRELATION_HEADER;
import static dae.pc.simulator.config.RequestIds.CORRELATION_ID;
import static dae.pc.simulator.config.RequestIds.REQUEST_HEADER;
import static dae.pc.simulator.config.RequestIds.REQUEST_ID;

/**
 * Gives each request its request and correlation ids, see RequestIds: the caller's, if they're valid, or new ones, a
 * new request's correlation id being its request id. They're in the MDC, so in every log line of the request, the
 * request's attributes, the response's headers, and the attributes of the request's span. It runs after the
 * observation filter, so the span has started, and before Spring Security's, so a refused request has them too, and
 * again on an error dispatch, which has its own MDC.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
public class RequestIdFilter extends OncePerRequestFilter {

    private final ObjectProvider<Tracer> tracer;

    public RequestIdFilter(ObjectProvider<Tracer> tracer) {
        this.tracer = tracer;
    }

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = idOf(request, REQUEST_ID, request.getHeader(REQUEST_HEADER), null);
        String correlationId = idOf(request, CORRELATION_ID, request.getHeader(CORRELATION_HEADER), requestId);
        response.setHeader(REQUEST_HEADER, requestId);
        response.setHeader(CORRELATION_HEADER, correlationId);
        Tracer t = tracer.getIfAvailable();
        Span span = t != null ? t.currentSpan() : null;
        if (span != null) {
            span.tag("request.id", requestId);
            span.tag("correlation.id", correlationId);
        }
        try (MDC.MDCCloseable r = MDC.putCloseable(REQUEST_ID, requestId);
             MDC.MDCCloseable c = MDC.putCloseable(CORRELATION_ID, correlationId)) {
            chain.doFilter(request, response);
        }
    }

    /** An error dispatch's request already has its ids, the filter only sets the MDC again. */
    @Override
    protected void doFilterNestedErrorDispatch(HttpServletRequest request, HttpServletResponse response,
                                               FilterChain chain) throws ServletException, IOException {
        doFilterInternal(request, response, chain);
    }

    /** The request's id, from its attribute, set on its first dispatch, the caller's header, fallback or a new one. */
    private static String idOf(HttpServletRequest request, String attribute, String header, String fallback) {
        if (request.getAttribute(attribute) instanceof String id) {
            return id;
        }
        String id = RequestIds.valid(header) ? header : fallback != null ? fallback : RequestIds.newId();
        request.setAttribute(attribute, id);
        return id;
    }
}
