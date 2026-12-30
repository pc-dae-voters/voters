package dae.pc.voters.config;

import org.slf4j.MDC;
import org.springframework.boot.task.ThreadPoolTaskSchedulerCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;

/**
 * Each run of a scheduled task, e.g. the daily sync of the citizens' users, has its own correlation id, see RequestIds,
 * in its log lines.
 */
@Configuration(proxyBeanMethods = false)
public class SchedulingConfig {

    @Bean
    ThreadPoolTaskSchedulerCustomizer correlatedTasks() {
        return scheduler -> scheduler.setTaskDecorator(correlated());
    }

    static TaskDecorator correlated() {
        return task -> () -> {
            try (MDC.MDCCloseable c = MDC.putCloseable(RequestIds.CORRELATION_ID, RequestIds.newId())) {
                task.run();
            }
        };
    }
}
