package dae.pc.simulator.service;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import dae.pc.simulator.ApiException;
import dae.pc.simulator.manager.ManagerClient;

/**
 * The simulator's settings, sim_config, see docs/spec/elections.md section 10.6: a JSON value for each key, checked
 * against its range before it's saved.
 */
@Service
public class SettingsService {

    /** A setting's kind and range. */
    public record Setting(String kind, double min, double max, List<String> options, String description) {

        static Setting number(double min, double max, String description) {
            return new Setting("number", min, max, null, description);
        }

        static Setting integer(double min, double max, String description) {
            return new Setting("integer", min, max, null, description);
        }
    }

    public static final Map<String, Setting> SETTINGS = new LinkedHashMap<>();

    static {
        SETTINGS.put("workers.count", Setting.integer(1, 32, "Simulation workers"));
        SETTINGS.put("births.perThousand", Setting.number(0, 50, "Births a year per thousand people"));
        SETTINGS.put("deaths.gompertzA", Setting.number(0, 0.01, "Gompertz mortality at birth"));
        SETTINGS.put("deaths.gompertzB", Setting.number(0, 0.5, "Gompertz mortality growth a year of age"));
        SETTINGS.put("deaths.infant", Setting.number(0, 0.1, "Deaths in the first year of life"));
        SETTINGS.put("registration.at18Probability", Setting.number(0, 1, "Share who register to vote at 18"));
        SETTINGS.put("registration.maxDelayDays", Setting.integer(0, 365, "Most days after turning 18 they register"));
        SETTINGS.put("marriages.perThousandAdults", Setting.number(0, 50, "Marriages a year per thousand adults"));
        SETTINGS.put("divorces.perThousandMarriages", Setting.number(0, 100, "Divorces a year per thousand marriages"));
        SETTINGS.put("moves.perThousandHouseholds", Setting.number(0, 500, "Moves a year per thousand households"));
        SETTINGS.put("moves.otherConstituencyShare", Setting.number(0, 1, "Share of moves to another constituency"));
        SETTINGS.put("immigration.perThousand", Setting.number(0, 50, "Immigrants a year per thousand people"));
        SETTINGS.put("nominations.daysBefore", Setting.integer(1, 60, "Days before polling day candidates are nominated"));
        SETTINGS.put("nominations.autoFill", new Setting("option", 0, 0,
                List.of("NATIONAL_AND_BY_ELECTION", "NATIONAL", "BY_ELECTION", "NONE"), "Elections the simulator nominates for"));
        SETTINGS.put("pollingDayMaxRate", Setting.number(1, 1440, "Fastest clock rate on polling day"));
        SETTINGS.put("population.mode", new Setting("option", 0, 0, List.of("api", "direct"),
                "Record births, deaths, marriages, moves and registrations through the voters API, or in the database"));
        SETTINGS.put("voting.enabled", new Setting("boolean", 0, 0, null, "The simulator votes on polling day"));
        SETTINGS.put("voting.hourlyWeights", new Setting("weights", 0, 1000, null, "Share of the day's votes in each hour"));
        SETTINGS.put("voting.mode", new Setting("option", 0, 0, List.of("api", "direct"),
                "Vote through the voters API, signing each voter in, or in the database"));
        SETTINGS.put("voting.apiBatch", Setting.integer(1, 10000, "Most votes through the API a worker casts a tick"));
        SETTINGS.put("voting.apiConcurrency", Setting.integer(1, 64, "Votes through the API a worker casts at once"));
        SETTINGS.put("voting.defaultTurnout", Setting.number(0, 1, "Turnout when an election has no forecast"));
        SETTINGS.put("voting.spoiltShare", Setting.number(0, 0.1, "Share of ballots spoilt"));
        SETTINGS.put("voting.localNoise", Setting.number(0, 0.2, "Random swing in each constituency"));
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ManagerClient manager;

    public SettingsService(JdbcTemplate jdbc, ObjectMapper mapper, ManagerClient manager) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.manager = manager;
    }

    /** Every setting's value, and the settings' kinds and ranges. */
    public Map<String, Object> settings() {
        ObjectNode values = mapper.createObjectNode();
        jdbc.query("SELECT key, value::text FROM sim_config ORDER BY key", rs -> {
            values.set(rs.getString(1), read(rs.getString(2)));
        });
        if (!values.has("workers.count")) {
            // Not set, the manager's default applies, its SIM_WORKERS
            JsonNode status = manager.statusOrNull();
            if (status != null && status.hasNonNull("requestedWorkers")) {
                values.set("workers.count", status.get("requestedWorkers"));
            }
        }
        return Map.of("values", values, "settings", SETTINGS);
    }

    /** Saves the settings given, all or none. */
    @Transactional
    public Map<String, Object> update(JsonNode changes) {
        if (changes == null || !changes.isObject() || changes.isEmpty()) {
            throw ApiException.badRequest("Give the settings to change, e.g. {\"births.perThousand\": 11}");
        }
        for (Iterator<Map.Entry<String, JsonNode>> it = changes.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> e = it.next();
            validate(e.getKey(), e.getValue());
        }
        changes.fields().forEachRemaining(e -> jdbc.update("""
                INSERT INTO sim_config (key, value) VALUES (?, ?::jsonb)
                ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated = clock_timestamp()""",
                e.getKey(), e.getValue().toString()));
        manager.reload();
        return settings();
    }

    /** Checks a setting's value, a bad request if it's out of range. */
    public static void validate(String key, JsonNode value) {
        Setting s = SETTINGS.get(key);
        if (s == null) {
            throw ApiException.badRequest("There's no setting " + key);
        }
        switch (s.kind()) {
            case "number", "integer" -> {
                if (value == null || !value.isNumber()) {
                    throw ApiException.badRequest(key + " must be a number");
                }
                double v = value.asDouble();
                if ("integer".equals(s.kind()) && v != Math.rint(v)) {
                    throw ApiException.badRequest(key + " must be a whole number");
                }
                if (v < s.min() || v > s.max()) {
                    throw ApiException.badRequest(key + " must be from " + fmt(s.min()) + " to " + fmt(s.max()));
                }
            }
            case "boolean" -> {
                if (value == null || !value.isBoolean()) {
                    throw ApiException.badRequest(key + " must be true or false");
                }
            }
            case "option" -> {
                if (value == null || !value.isTextual() || !s.options().contains(value.asText())) {
                    throw ApiException.badRequest(key + " must be one of " + String.join(", ", s.options()));
                }
            }
            case "weights" -> validateWeights(key, value);
            default -> throw new IllegalStateException(s.kind());
        }
    }

    private static void validateWeights(String key, JsonNode value) {
        if (value == null || !value.isObject() || value.isEmpty()) {
            throw ApiException.badRequest(key + " must be weights by hour, e.g. {\"7\": 8, \"8\": 9}");
        }
        double total = 0;
        for (Iterator<Map.Entry<String, JsonNode>> it = value.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> e = it.next();
            int hour;
            try {
                hour = Integer.parseInt(e.getKey());
            } catch (NumberFormatException ex) {
                hour = -1;
            }
            if (hour < 0 || hour > 23) {
                throw ApiException.badRequest(key + "'s hours must be from 0 to 23");
            }
            if (!e.getValue().isNumber() || e.getValue().asDouble() < 0 || e.getValue().asDouble() > 1000) {
                throw ApiException.badRequest(key + "'s weights must be numbers from 0 to 1000");
            }
            total += e.getValue().asDouble();
        }
        if (total <= 0) {
            throw ApiException.badRequest(key + " must have a weight above 0");
        }
    }

    private static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    private JsonNode read(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            return mapper.getNodeFactory().nullNode();
        }
    }

    public static Set<String> keys() {
        return SETTINGS.keySet();
    }
}
