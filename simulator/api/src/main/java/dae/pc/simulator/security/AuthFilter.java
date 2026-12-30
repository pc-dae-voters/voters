package dae.pc.simulator.security;

import java.io.IOException;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.fasterxml.jackson.databind.ObjectMapper;

import dae.pc.simulator.ApiException;
import dae.pc.simulator.config.RequestIds;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Requires a voters-api bearer token on /api/simulator: the simulator scope's READ role to read, UPDATE to change
 * anything. The user is the request's "user" attribute.
 */
@Component
public class AuthFilter extends OncePerRequestFilter {

    public static final String USER = "user";

    private final VotersAuth auth;
    private final ObjectMapper mapper;

    public AuthFilter(VotersAuth auth, ObjectMapper mapper) {
        this.auth = auth;
        this.mapper = mapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/simulator");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7) || header.length() <= 7) {
            problem(request, response, HttpStatus.UNAUTHORIZED, "Sign in to use the simulator");
            return;
        }
        Optional<VotersUser> user;
        try {
            user = auth.user(header.substring(7).trim());
        } catch (ApiException e) {
            problem(request, response, e.status(), e.getMessage());
            return;
        }
        if (user.isEmpty()) {
            problem(request, response, HttpStatus.UNAUTHORIZED, "Your sign in has expired, sign in again");
            return;
        }
        String method = request.getMethod();
        String operation = "GET".equals(method) || "HEAD".equals(method) ? "READ" : "UPDATE";
        if (!user.get().can(operation)) {
            problem(request, response, HttpStatus.FORBIDDEN, "READ".equals(operation)
                    ? "You don't have access to the simulator" : "You can't change the simulator");
            return;
        }
        request.setAttribute(USER, user.get());
        chain.doFilter(request, response);
    }

    private void problem(HttpServletRequest request, HttpServletResponse response, HttpStatus status, String detail)
            throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        if (status == HttpStatus.UNAUTHORIZED) {
            response.setHeader("WWW-Authenticate", "Bearer");
        }
        java.util.Map<String, Object> problem = new java.util.LinkedHashMap<>(
                java.util.Map.of("status", status.value(), "title", status.getReasonPhrase(), "detail", detail));
        if (request.getAttribute(RequestIds.REQUEST_ID) instanceof String id) {
            problem.put(RequestIds.REQUEST_ID, id);
        }
        mapper.writeValue(response.getOutputStream(), problem);
    }
}
