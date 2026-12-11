package dae.pc.voters.config;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class SimClockTest {

    private static final Instant ANCHOR = Instant.parse("2026-12-10T12:00:00Z");
    private static final LocalDateTime SIM = LocalDateTime.parse("2027-01-01T07:00:00");

    @Test
    void advancesAtTheEffectiveRate() {
        var state = new SimClock.State(ANCHOR, SIM, 1440, 24, false, null);
        // An hour of real time is a day at 24 virtual seconds a second, the capped rate, not the requested 1440
        assertThat(state.at(ANCHOR.plusSeconds(3600))).isEqualTo(SIM.plusDays(1));
        assertThat(state.at(ANCHOR.plusSeconds(150))).isEqualTo(SIM.plusHours(1));
    }

    @Test
    void realTimeAtRateOne() {
        var state = new SimClock.State(ANCHOR, SIM, 1, 1, false, null);
        assertThat(state.at(ANCHOR.plusSeconds(90))).isEqualTo(SIM.plusSeconds(90));
    }

    @Test
    void stopsWhenPaused() {
        var state = new SimClock.State(ANCHOR, SIM, 24, 24, true, null);
        assertThat(state.at(ANCHOR.plusSeconds(86400))).isEqualTo(SIM);
    }
}
