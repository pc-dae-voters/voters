package dae.pc.simulator;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import dae.pc.simulator.service.ForecastService;

class ForecastValidationTest {

    private static final Set<String> PARTIES = Set.of("CON", "LAB", "LD", "RUK", "GREEN", "SNP", "PC", "OTHER");
    private final ObjectMapper mapper = new ObjectMapper();

    private void validate(String json) throws Exception {
        ForecastService.validate(mapper.readTree(json), PARTIES);
    }

    @Test
    void acceptsTheSpecExample() {
        assertThatCode(() -> validate("""
                {"turnout": 0.62, "turnoutByConstituency": {"123": 0.55}, "model": "PROPORTIONAL",
                 "shares": {"GB": {"CON": 0.22, "LAB": 0.30, "LD": 0.13, "RUK": 0.20, "GREEN": 0.09, "OTHER": 0.06},
                            "Scotland": {"SNP": 0.33}, "Wales": {"PC": 0.14}, "Northern Ireland": null},
                 "localNoise": 0.02}""")).doesNotThrowAnyException();
        assertThatCode(() -> validate("{}")).doesNotThrowAnyException();
    }

    @Test
    void rejectsBadForecasts() {
        assertThatThrownBy(() -> validate("{\"turnot\": 0.6}")).isInstanceOf(ApiException.class).hasMessageContaining("no turnot");
        assertThatThrownBy(() -> validate("{\"turnout\": 1.5}")).hasMessageContaining("turnout");
        assertThatThrownBy(() -> validate("{\"model\": \"CUBE\"}")).hasMessageContaining("UNIFORM or PROPORTIONAL");
        assertThatThrownBy(() -> validate("{\"shares\": {\"GB\": {\"LAB\": 0.6, \"CON\": 0.5}}}")).hasMessageContaining("more than 1");
        assertThatThrownBy(() -> validate("{\"shares\": {\"GB\": {\"XYZ\": 0.1}}}")).hasMessageContaining("no party XYZ");
        assertThatThrownBy(() -> validate("{\"shares\": {\"Mars\": {}}}")).hasMessageContaining("regions");
        assertThatThrownBy(() -> validate("{\"turnoutByConstituency\": {\"abc\": 0.5}}")).hasMessageContaining("constituency ids");
        assertThatThrownBy(() -> validate("[]")).hasMessageContaining("must be an object");
    }
}
