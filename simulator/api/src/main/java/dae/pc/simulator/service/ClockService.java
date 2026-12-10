package dae.pc.simulator.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;

import dae.pc.simulator.ApiException;
import dae.pc.simulator.manager.ManagerClient;

/**
 * The virtual clock, the sim_clock row, see db/sim-clock.sql. Every change re-anchors the clock at the current virtual
 * time, so it never jumps or goes backwards.
 */
@Service
public class ClockService {

    public static final Map<String, Integer> PRESETS = Map.of("REAL_TIME", 1, "DAY_AN_HOUR", 24, "DAY_A_MINUTE", 1440);
    public static final int MAX_RATE = 1440;

    private final JdbcTemplate jdbc;
    private final ManagerClient manager;

    public ClockService(JdbcTemplate jdbc, ManagerClient manager) {
        this.jdbc = jdbc;
        this.manager = manager;
    }

    public Map<String, Object> clock() {
        Map<String, Object> clock = new LinkedHashMap<>(jdbc.queryForMap("""
                SELECT to_char(sim_now(), 'YYYY-MM-DD"T"HH24:MI:SS') AS "simNow", rate::float8 AS rate,
                       effective_rate::float8 AS "effectiveRate", paused, processed_date::text AS "processedDate",
                       sim_today() - processed_date AS "lagDays"
                FROM sim_clock WHERE id = 1"""));
        JsonNode status = manager.statusOrNull();
        clock.put("cappedBy", status != null && status.hasNonNull("cappedBy") ? status.get("cappedBy").asText() : null);
        clock.put("managerError", status != null && status.hasNonNull("error") ? status.get("error").asText() : null);
        clock.put("managerAvailable", status != null);
        return clock;
    }

    /** Sets the rate, a number from 1 to 1440 or a preset. */
    public Map<String, Object> setRate(Double rate, String preset) {
        double value;
        if (preset != null) {
            Integer p = PRESETS.get(preset);
            if (p == null) {
                throw ApiException.badRequest("preset must be one of " + String.join(", ", PRESETS.keySet()));
            }
            value = p;
        } else if (rate != null) {
            value = rate;
        } else {
            throw ApiException.badRequest("Give a rate or a preset");
        }
        if (!(value >= 1 && value <= MAX_RATE)) {
            throw ApiException.badRequest("rate must be from 1, real time, to 1440, a day a minute");
        }
        jdbc.queryForObject("SELECT sim_set_clock(?::numeric)", Object.class, value);
        manager.reload();
        return clock();
    }

    public Map<String, Object> setPaused(boolean paused) {
        jdbc.queryForObject("SELECT sim_set_clock(NULL, NULL, ?)", Object.class, paused);
        manager.reload();
        return clock();
    }

    /** Moves the clock forward, to a date or time, or by a number of days. */
    public Map<String, Object> advance(String to, Integer days) {
        LocalDateTime target;
        if (to != null) {
            target = parse(to);
        } else if (days != null) {
            if (days < 1 || days > 3660) {
                throw ApiException.badRequest("days must be from 1 to 3660");
            }
            target = jdbc.queryForObject("SELECT sim_now()", LocalDateTime.class).plusDays(days);
        } else {
            throw ApiException.badRequest("Give a date to advance to, or a number of days");
        }
        try {
            jdbc.queryForObject("SELECT sim_advance(?)", Object.class, target);
        } catch (DataIntegrityViolationException e) {
            throw ApiException.badRequest("The clock can't go backwards");
        }
        manager.reload();
        return clock();
    }

    private static LocalDateTime parse(String to) {
        try {
            return to.length() <= 10 ? LocalDate.parse(to).atStartOfDay() : LocalDateTime.parse(to);
        } catch (RuntimeException e) {
            throw ApiException.badRequest("to must be a date, e.g. 2027-03-01, or a time, e.g. 2027-03-01T07:00");
        }
    }
}
