package dae.pc.simulator.controller;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.JsonNode;

import dae.pc.simulator.ApiException;
import dae.pc.simulator.service.ClockService;
import dae.pc.simulator.service.ForecastService;
import dae.pc.simulator.service.SettingsService;
import dae.pc.simulator.service.SimulationService;

/**
 * The simulator's API, see docs/spec/elections.md section 10.2. AuthFilter checks the user's access first.
 */
@RestController
@RequestMapping("/api/simulator")
public class SimulatorController {

    public record RateRequest(Double rate, String preset) {}

    public record AdvanceRequest(String to, Integer days) {}

    public record PausedRequest(Boolean paused) {}

    public record WorkersRequest(Integer count) {}

    public record ExclusionRequest(Integer citizenId, String reason) {}

    private final ClockService clock;
    private final SettingsService settings;
    private final ForecastService forecasts;
    private final SimulationService simulation;

    public SimulatorController(ClockService clock, SettingsService settings, ForecastService forecasts,
                               SimulationService simulation) {
        this.clock = clock;
        this.settings = settings;
        this.forecasts = forecasts;
        this.simulation = simulation;
    }

    @GetMapping("/clock")
    public Map<String, Object> clock() {
        return clock.clock();
    }

    @PutMapping("/clock/rate")
    public Map<String, Object> rate(@RequestBody RateRequest request) {
        return clock.setRate(request.rate(), request.preset());
    }

    @PostMapping("/clock/advance")
    public Map<String, Object> advance(@RequestBody AdvanceRequest request) {
        return clock.advance(request.to(), request.days());
    }

    @PutMapping("/clock/paused")
    public Map<String, Object> paused(@RequestBody PausedRequest request) {
        if (request.paused() == null) {
            throw ApiException.badRequest("paused must be true or false");
        }
        return clock.setPaused(request.paused());
    }

    @GetMapping("/workers")
    public JsonNode workers() {
        return simulation.workers();
    }

    @PutMapping("/workers")
    public JsonNode setWorkers(@RequestBody WorkersRequest request) {
        return simulation.setWorkers(request.count());
    }

    @PostMapping("/workers/retry")
    public Map<String, Object> retryFailed() {
        return simulation.retryFailed();
    }

    @GetMapping("/config")
    public Map<String, Object> config() {
        return settings.settings();
    }

    @PutMapping("/config")
    public Map<String, Object> setConfig(@RequestBody JsonNode changes) {
        return settings.update(changes);
    }

    @GetMapping("/elections")
    public List<Map<String, Object>> elections() {
        return forecasts.elections();
    }

    @GetMapping("/elections/{id}/forecast")
    public Map<String, Object> forecast(@PathVariable int id) {
        return forecasts.forecast(id);
    }

    @PutMapping("/elections/{id}/forecast")
    public Map<String, Object> setForecast(@PathVariable int id, @RequestBody JsonNode settings) {
        return forecasts.update(id, settings);
    }

    @PostMapping("/elections/{id}/projection")
    public JsonNode projection(@PathVariable int id, @RequestBody JsonNode settings) {
        return forecasts.projection(id, settings);
    }

    @GetMapping("/events")
    public List<Map<String, Object>> events(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return simulation.events(from, to);
    }

    @GetMapping("/exclusions")
    public List<Map<String, Object>> exclusions() {
        return simulation.exclusions();
    }

    @PostMapping("/exclusions")
    public List<Map<String, Object>> exclude(@RequestBody ExclusionRequest request) {
        return simulation.exclude(request.citizenId(), request.reason());
    }

    @DeleteMapping("/exclusions")
    public List<Map<String, Object>> include(@RequestParam Integer citizenId) {
        return simulation.include(citizenId);
    }
}
