package dae.pc.voters.config;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Each run of a scheduled task has its own correlation id.
 */
class SchedulingConfigTest {

    @Test
    void eachRunHasItsOwnCorrelationId() {
        List<String> ids = new ArrayList<>();
        Runnable task = SchedulingConfig.correlated().decorate(() -> ids.add(MDC.get("correlationId")));
        task.run();
        task.run();
        assertThat(ids).hasSize(2).allMatch(RequestIds::valid);
        assertThat(ids.get(0)).isNotEqualTo(ids.get(1));
        assertThat(MDC.get("correlationId")).as("cleared after the run").isNull();
    }
}
