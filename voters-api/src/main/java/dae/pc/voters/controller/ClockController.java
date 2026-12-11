package dae.pc.voters.controller;

import dae.pc.voters.config.SimClock;
import dae.pc.voters.dto.ClockDto;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The virtual clock, for every signed in user. The simulator's API changes it.
 */
@RestController
@RequestMapping("/api/clock")
public class ClockController {

    private final SimClock clock;

    public ClockController(SimClock clock) {
        this.clock = clock;
    }

    @GetMapping
    public ClockDto clock() {
        SimClock.State state = clock.state();
        var now = clock.now();
        return state == null
                ? new ClockDto(now, now.toLocalDate(), 1.0, 1.0, false)
                : new ClockDto(now, now.toLocalDate(), state.rate(), state.effectiveRate(), state.paused());
    }
}
