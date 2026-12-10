package dae.pc.voters.dto;

import java.time.LocalDate;
import java.util.Map;

/**
 * The seats by party on a date when they changed, a declaration or a vacancy, for the seats over time chart.
 *
 * @param event what happened, e.g. the election's name or "Vacancy: Aldershot"
 */
public record HistoryPointDto(LocalDate date, String event, Map<String, Integer> seats, int vacant) {
}
