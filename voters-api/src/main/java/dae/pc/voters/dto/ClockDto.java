package dae.pc.voters.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * The virtual clock: the virtual time and date, UK local time, the requested rate and the rate it's running at, in
 * virtual seconds per real second, e.g. 24 is a day an hour, and whether it's paused.
 */
public record ClockDto(
        LocalDateTime simNow,
        LocalDate simToday,
        Double rate,
        Double effectiveRate,
        boolean paused
) {
}
