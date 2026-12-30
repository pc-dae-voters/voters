package dae.pc.simulator.config;

import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestInterceptor;

/**
 * The calls to voters-api and sim-manager send the current request's correlation id, see RequestIds, and a new
 * request id each, so their logs can be found from sim-api's.
 */
@Configuration(proxyBeanMethods = false)
public class RequestIdClientConfig {

    @Bean
    RestClientCustomizer requestIds() {
        return builder -> builder.requestInterceptor(interceptor());
    }

    static ClientHttpRequestInterceptor interceptor() {
        return (request, body, execution) -> {
            if (!request.getHeaders().containsKey(RequestIds.REQUEST_HEADER)) {
                request.getHeaders().set(RequestIds.REQUEST_HEADER, RequestIds.newId());
            }
            String correlationId = RequestIds.correlationId();
            if (correlationId != null && !request.getHeaders().containsKey(RequestIds.CORRELATION_HEADER)) {
                request.getHeaders().set(RequestIds.CORRELATION_HEADER, correlationId);
            }
            return execution.execute(request, body);
        };
    }
}
