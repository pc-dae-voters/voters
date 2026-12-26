package dae.pc.simulator.service;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dae.pc.simulator.ApiException;
import dae.pc.simulator.manager.ManagerClient;

/**
 * The workers, the daily totals and the citizens the simulator never acts for.
 */
@Service
public class SimulationService {

    private final JdbcTemplate jdbc;
    private final ManagerClient manager;
    private final ObjectMapper mapper;

    public SimulationService(JdbcTemplate jdbc, ManagerClient manager, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.manager = manager;
        this.mapper = mapper;
    }

    public JsonNode workers() {
        return manager.status();
    }

    /**
     * Sets the worker count, which the manager applies between simulated days, or with no count or 0 lets the manager
     * choose it to keep up with the simulation.
     */
    public JsonNode setWorkers(Integer count) {
        if (count == null || count == 0) {
            jdbc.update("DELETE FROM sim_config WHERE key = 'workers.count'");
            manager.reload();
            return manager.statusOrNull();
        }
        if (count < 1 || count > 32) {
            throw ApiException.badRequest("count must be from 1 to 32, or 0 for the manager to choose it");
        }
        jdbc.update("""
                INSERT INTO sim_config (key, value) VALUES ('workers.count', to_jsonb(?))
                ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated = clock_timestamp()""", count);
        manager.reload();
        return manager.statusOrNull();
    }

    /** Retries the failed daily tasks now, e.g. after processing stopped, returning how many and the manager's status. */
    public Map<String, Object> retryFailed() {
        int retried = manager.retry();
        JsonNode status = manager.statusOrNull();
        return status == null ? Map.of("retried", retried) : Map.of("retried", retried, "status", status);
    }

    /** Daily totals, the last 90 days by default. */
    public List<Map<String, Object>> events(LocalDate from, LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw ApiException.badRequest("from is after to");
        }
        return jdbc.query("""
                SELECT sim_date::text, counts::text FROM sim_events
                WHERE sim_date >= COALESCE(?::date, sim_today() - 90) AND sim_date <= COALESCE(?::date, sim_today())
                ORDER BY sim_date""", (rs, i) -> Map.of("date", rs.getString(1), "counts", read(rs.getString(2))), from, to);
    }

    public List<Map<String, Object>> exclusions() {
        return jdbc.queryForList("""
                SELECT e.citizen_id AS "citizenId", concat_ws(' ', fn.name, sn.name) AS name, e.reason
                FROM sim_excluded_citizens e JOIN citizen c ON c.id = e.citizen_id
                LEFT JOIN first_names fn ON fn.id = c.first_name_id LEFT JOIN surnames sn ON sn.id = c.surname_id
                ORDER BY e.citizen_id""");
    }

    public List<Map<String, Object>> exclude(Integer citizenId, String reason) {
        if (citizenId == null) {
            throw ApiException.badRequest("citizenId is required");
        }
        if (reason != null && reason.length() > 255) {
            throw ApiException.badRequest("reason must be at most 255 characters");
        }
        try {
            jdbc.update("""
                    INSERT INTO sim_excluded_citizens (citizen_id, reason) VALUES (?, ?)
                    ON CONFLICT (citizen_id) DO UPDATE SET reason = EXCLUDED.reason""", citizenId, reason);
        } catch (DataIntegrityViolationException e) {
            throw ApiException.notFound("There's no citizen " + citizenId);
        }
        return exclusions();
    }

    public List<Map<String, Object>> include(Integer citizenId) {
        if (citizenId == null) {
            throw ApiException.badRequest("citizenId is required");
        }
        if (jdbc.update("DELETE FROM sim_excluded_citizens WHERE citizen_id = ?", citizenId) == 0) {
            throw ApiException.notFound("Citizen " + citizenId + " isn't excluded");
        }
        return exclusions();
    }

    private Object read(String json) {
        try {
            return mapper.readTree(json);
        } catch (JsonProcessingException e) {
            return Map.of();
        }
    }
}
