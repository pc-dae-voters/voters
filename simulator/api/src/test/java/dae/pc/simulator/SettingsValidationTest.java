package dae.pc.simulator;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dae.pc.simulator.service.SettingsService;

class SettingsValidationTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode json(String s) throws Exception {
        return mapper.readTree(s);
    }

    @Test
    void acceptsValuesInRange() throws Exception {
        assertThatCode(() -> SettingsService.validate("births.perThousand", json("11.5"))).doesNotThrowAnyException();
        assertThatCode(() -> SettingsService.validate("workers.count", json("32"))).doesNotThrowAnyException();
        assertThatCode(() -> SettingsService.validate("voting.enabled", json("false"))).doesNotThrowAnyException();
        assertThatCode(() -> SettingsService.validate("nominations.autoFill", json("\"NATIONAL\""))).doesNotThrowAnyException();
        assertThatCode(() -> SettingsService.validate("voting.hourlyWeights", json("{\"7\": 8, \"21\": 0}"))).doesNotThrowAnyException();
    }

    @Test
    void rejectsValuesOutOfRange() throws Exception {
        assertThatThrownBy(() -> SettingsService.validate("workers.count", json("33")))
                .isInstanceOf(ApiException.class).hasMessageContaining("from 1 to 32");
        assertThatThrownBy(() -> SettingsService.validate("workers.count", json("2.5")))
                .hasMessageContaining("whole number");
        assertThatThrownBy(() -> SettingsService.validate("voting.defaultTurnout", json("1.2")))
                .hasMessageContaining("from 0 to 1");
        assertThatThrownBy(() -> SettingsService.validate("births.perThousand", json("\"ten\"")))
                .hasMessageContaining("must be a number");
        assertThatThrownBy(() -> SettingsService.validate("voting.enabled", json("1")))
                .hasMessageContaining("true or false");
        assertThatThrownBy(() -> SettingsService.validate("nominations.autoFill", json("\"SOMETIMES\"")))
                .hasMessageContaining("must be one of");
    }

    @Test
    void rejectsUnknownSettingsAndBadWeights() throws Exception {
        assertThatThrownBy(() -> SettingsService.validate("births.perDay", json("1"))).hasMessageContaining("no setting");
        assertThatThrownBy(() -> SettingsService.validate("voting.hourlyWeights", json("{\"24\": 1}")))
                .hasMessageContaining("0 to 23");
        assertThatThrownBy(() -> SettingsService.validate("voting.hourlyWeights", json("{\"7\": 0}")))
                .hasMessageContaining("above 0");
        assertThatThrownBy(() -> SettingsService.validate("voting.hourlyWeights", json("[1, 2]")))
                .hasMessageContaining("weights by hour");
    }
}
