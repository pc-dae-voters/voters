package dae.pc.simulator.service;

import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dae.pc.simulator.ApiException;
import dae.pc.simulator.manager.ManagerClient;

/**
 * Each election's forecast, sim_election_settings, see docs/spec/elections.md section 10.7: turnout, vote shares in
 * Great Britain and each nation, and the model. They can be changed until polling day starts.
 */
@Service
public class ForecastService {

    public static final Set<String> FIELDS = Set.of("turnout", "turnoutByConstituency", "model", "shares", "localNoise");
    public static final Set<String> REGIONS = Set.of("GB", "England", "Scotland", "Wales", "Northern Ireland");
    public static final Set<String> MODELS = Set.of("UNIFORM", "PROPORTIONAL");

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ManagerClient manager;

    public ForecastService(JdbcTemplate jdbc, ObjectMapper mapper, ManagerClient manager) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.manager = manager;
    }

    /** Elections that are scheduled or open, with their forecasts. */
    public List<Map<String, Object>> elections() {
        return jdbc.queryForList("""
                SELECT e.id, e.name, e.election_date::text AS "electionDate", e.type, e.status,
                       (SELECT count(*) FROM contests c WHERE c.election_id = e.id) AS contests,
                       (SELECT count(*) FROM candidates c JOIN contests ct ON ct.id = c.contest_id
                        WHERE ct.election_id = e.id AND c.party_code <> 'INVALID') AS candidates,
                       s.settings IS NOT NULL AS "hasForecast",
                       COALESCE(s.locked, false) OR e.status <> 'SCHEDULED' OR e.election_date <= sim_today() AS locked
                FROM elections e LEFT JOIN sim_election_settings s ON s.election_id = e.id
                WHERE e.status IN ('SCHEDULED', 'OPEN')
                ORDER BY e.election_date, e.id""");
    }

    public Map<String, Object> forecast(int electionId) {
        Map<String, Object> e = election(electionId);
        String settings = jdbc.query("SELECT settings::text FROM sim_election_settings WHERE election_id = ?",
                rs -> rs.next() ? rs.getString(1) : null, electionId);
        e.put("settings", settings == null ? null : read(settings));
        return e;
    }

    @Transactional
    public Map<String, Object> update(int electionId, JsonNode settings) {
        Map<String, Object> e = election(electionId);
        if (Boolean.TRUE.equals(e.get("locked"))) {
            throw ApiException.conflict("Polling day has started, the forecast can't be changed");
        }
        validate(settings, parties());
        jdbc.update("""
                INSERT INTO sim_election_settings (election_id, settings) VALUES (?, ?::jsonb)
                ON CONFLICT (election_id) DO UPDATE SET settings = EXCLUDED.settings, updated = clock_timestamp()""",
                electionId, settings.toString());
        manager.reload();
        return forecast(electionId);
    }

    /** Projected seats from forecast settings, not saved. */
    public JsonNode projection(int electionId, JsonNode settings) {
        election(electionId);
        validate(settings, parties());
        return manager.projection(electionId, settings);
    }

    private Map<String, Object> election(int electionId) {
        try {
            return jdbc.queryForMap("""
                    SELECT e.id, e.name, e.election_date::text AS "electionDate", e.type, e.status,
                           COALESCE(s.locked, false) OR e.status <> 'SCHEDULED' OR e.election_date <= sim_today() AS locked
                    FROM elections e LEFT JOIN sim_election_settings s ON s.election_id = e.id WHERE e.id = ?""", electionId);
        } catch (EmptyResultDataAccessException ex) {
            throw ApiException.notFound("There's no election " + electionId);
        }
    }

    private Set<String> parties() {
        Set<String> codes = new HashSet<>(jdbc.queryForList("SELECT code FROM parties WHERE code <> 'INVALID'", String.class));
        codes.add("OTHER");
        return codes;
    }

    /** Checks forecast settings, a bad request if they're not valid. */
    public static void validate(JsonNode s, Set<String> parties) {
        if (s == null || !s.isObject()) {
            throw ApiException.badRequest("The forecast must be an object, e.g. {\"turnout\": 0.62, \"shares\": {…}}");
        }
        for (Iterator<String> it = s.fieldNames(); it.hasNext(); ) {
            String f = it.next();
            if (!FIELDS.contains(f)) {
                throw ApiException.badRequest("A forecast has no " + f + ", it has " + String.join(", ", FIELDS.stream().sorted().toList()));
            }
        }
        fraction(s.get("turnout"), "turnout", 0, 1);
        fraction(s.get("localNoise"), "localNoise", 0, 0.2);
        JsonNode model = s.get("model");
        if (model != null && !model.isNull() && !(model.isTextual() && MODELS.contains(model.asText()))) {
            throw ApiException.badRequest("model must be UNIFORM or PROPORTIONAL");
        }
        JsonNode byConstituency = s.get("turnoutByConstituency");
        if (byConstituency != null && !byConstituency.isNull()) {
            if (!byConstituency.isObject()) {
                throw ApiException.badRequest("turnoutByConstituency must be turnouts by constituency id");
            }
            byConstituency.fields().forEachRemaining(e -> {
                if (!e.getKey().matches("\\d{1,9}")) {
                    throw ApiException.badRequest("turnoutByConstituency's keys must be constituency ids");
                }
                fraction(e.getValue(), "turnoutByConstituency." + e.getKey(), 0, 1);
            });
        }
        JsonNode shares = s.get("shares");
        if (shares != null && !shares.isNull()) {
            if (!shares.isObject()) {
                throw ApiException.badRequest("shares must be vote shares by region, e.g. {\"GB\": {\"LAB\": 0.3}}");
            }
            shares.fields().forEachRemaining(region -> {
                if (!REGIONS.contains(region.getKey())) {
                    throw ApiException.badRequest("shares' regions are " + String.join(", ", REGIONS.stream().sorted().toList()));
                }
                JsonNode byParty = region.getValue();
                if (byParty.isNull()) {
                    return;
                }
                if (!byParty.isObject()) {
                    throw ApiException.badRequest("shares." + region.getKey() + " must be shares by party code");
                }
                double total = 0;
                for (Iterator<Map.Entry<String, JsonNode>> it = byParty.fields(); it.hasNext(); ) {
                    Map.Entry<String, JsonNode> p = it.next();
                    if (!parties.contains(p.getKey())) {
                        throw ApiException.badRequest("There's no party " + p.getKey());
                    }
                    String name = "shares." + region.getKey() + "." + p.getKey();
                    fraction(p.getValue(), name, 0, 1);
                    total += p.getValue().asDouble();
                }
                if (total > 1.0001) {
                    throw ApiException.badRequest("shares." + region.getKey() + " add up to more than 1");
                }
            });
        }
    }

    private static void fraction(JsonNode v, String name, double min, double max) {
        if (v == null || v.isNull()) {
            return;
        }
        if (!v.isNumber() || v.asDouble() < min || v.asDouble() > max) {
            throw ApiException.badRequest(name + " must be a number from " + min + " to " + max);
        }
    }

    private JsonNode read(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            return null;
        }
    }
}
