package dae.pc.simulator.config;

import io.micrometer.observation.ObservationPredicate;
import io.micrometer.tracing.Tracer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.observation.ClientRequestObservationContext;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.scheduling.support.ScheduledTaskObservationContext;

import java.util.function.BooleanSupplier;

/**
 * Tracing, when management.tracing.enabled is true, see application.yml. A trace starts with a request, a scheduled
 * task or a call to another service, and everything else, e.g. a JDBC query or Spring Security's filters, is a span
 * only inside one of those. So the probes and the metrics, which the kubelet and the cluster's collector call every few
 * seconds on the management port, make no traces, not even of the queries the metrics run.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "management.tracing.enabled", havingValue = "true")
public class TracingConfig {

    @Bean
    ObservationPredicate tracedObservations(ObjectProvider<Tracer> tracer) {
        return predicate(() -> tracer.getObject().currentSpan() != null);
    }

    /** The observations that are traced, inTrace says whether there is a span now, e.g. a request's. */
    static ObservationPredicate predicate(BooleanSupplier inTrace) {
        return (name, context) -> {
            if (context instanceof ServerRequestObservationContext request) {
                return !request.getCarrier().getRequestURI().startsWith("/actuator");
            }
            if (context instanceof ScheduledTaskObservationContext || context instanceof ClientRequestObservationContext) {
                return true;
            }
            return inTrace.getAsBoolean();
        };
    }
}
