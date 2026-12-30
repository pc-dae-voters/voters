package dae.pc.voters.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import dae.pc.voters.metrics.VotersMetrics;
import dae.pc.voters.security.TokenAuthenticationConverter;
import dae.pc.voters.security.TokenService;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

import java.io.IOException;
import java.net.URI;

/**
 * The API needs a bearer token, from POST /api/auth/login, except to sign in. The web UI and API documentation
 * don't, nor do the health checks and metrics, which are on the management port, 8081, that the Service and ingress
 * don't expose, see management.server.port. There are no sessions or cookies, so no CSRF protection is needed. What each user can do is checked by
 * security.AccessControlAspect.
 */
@Configuration
@EnableScheduling
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, TokenService tokenService,
                                                   TokenAuthenticationConverter converter, ObjectMapper objectMapper,
                                                   VotersMetrics metrics) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/login").permitAll()
                        .requestMatchers("/api/**", "/actuator/metrics/**").authenticated()
                        .anyRequest().permitAll())
                .oauth2ResourceServer(oauth -> oauth
                        .jwt(jwt -> jwt.decoder(tokenService.decoder()).jwtAuthenticationConverter(converter))
                        .authenticationEntryPoint((request, response, e) -> {
                            metrics.tokenRejected(TokenAuthenticationConverter.rejectionReason(e.getMessage()));
                            problem(objectMapper, request, response, HttpStatus.UNAUTHORIZED, e.getMessage());
                        })
                        .accessDeniedHandler((request, response, e) ->
                                problem(objectMapper, request, response, HttpStatus.FORBIDDEN, e.getMessage())))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, e) -> problem(objectMapper, request, response,
                                HttpStatus.UNAUTHORIZED, "Sign in to use the API, see POST /api/auth/login")));
        return http.build();
    }

    private static void problem(ObjectMapper objectMapper, HttpServletRequest request, HttpServletResponse response,
                                HttpStatus status, String detail) throws IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setInstance(URI.create(request.getRequestURI()));
        if (request.getAttribute(RequestIds.REQUEST_ID) instanceof String id) {
            problem.setProperty(RequestIds.REQUEST_ID, id);
        }
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        if (status == HttpStatus.UNAUTHORIZED) {
            response.setHeader("WWW-Authenticate", "Bearer");
        }
        objectMapper.writeValue(response.getOutputStream(), problem);
    }

    /**
     * bcrypt, the hashes sync_citizen_users adds with a lower cost are rehashed with this one when the user signs in.
     */
    @Bean
    public PasswordEncoder passwordEncoder(@Value("${voters.security.password-rounds:10}") int rounds) {
        return new BCryptPasswordEncoder(rounds);
    }

    /**
     * Lets Swagger UI send a bearer token.
     */
    @Bean
    public OpenAPI openApi() {
        return new OpenAPI()
                .components(new Components().addSecuritySchemes("bearer",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer"));
    }
}
