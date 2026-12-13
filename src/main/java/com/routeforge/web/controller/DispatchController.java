package com.routeforge.web.controller;

import com.routeforge.application.dispatch.DispatchScenarios;
import com.routeforge.application.dispatch.DispatchSessions;
import com.routeforge.application.dispatch.DispatchSessions.Command;
import com.routeforge.simulation.DispatchSimulation.Snapshot;
import com.routeforge.simulation.IncidentConfig.Preset;
import com.routeforge.simulation.IncidentEngine.Type;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/dispatch")
public class DispatchController {
    private final DispatchScenarios scenarios;
    private final DispatchSessions sessions;

    public DispatchController(DispatchScenarios scenarios, DispatchSessions sessions) {
        this.scenarios = scenarios;
        this.sessions = sessions;
    }

    @GetMapping("/plans")
    public ResponseEntity<List<DispatchScenarios.PlanOption>> plans() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(scenarios.list());
    }

    @PostMapping("/simulations")
    public ResponseEntity<DispatchSessions.Opened> open(@Valid @RequestBody LoadRequest request) {
        DispatchSessions.Opened opened = sessions.open(scenarios.load(request.planId()));
        return ResponseEntity.created(URI.create("/api/dispatch/simulations/" + opened.id()))
                .cacheControl(CacheControl.noStore()).body(opened);
    }

    @GetMapping("/simulations/{simulationId}")
    public ResponseEntity<Snapshot> snapshot(@PathVariable UUID simulationId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(sessions.snapshot(simulationId));
    }

    @PostMapping("/simulations/{simulationId}/commands")
    public ResponseEntity<Snapshot> command(@PathVariable UUID simulationId,
                                             @Valid @RequestBody CommandRequest request) {
        Command command;
        try {
            command = Command.valueOf(request.command());
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("Unknown simulation command.", error);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(sessions.command(simulationId, command, request.speed(), request.preset(),
                        parseSeed(request.seed()), request.forcedIncident()));
    }

    private static Long parseSeed(String seed) {
        if (seed == null) {
            return null;
        }
        try {
            return Long.valueOf(seed);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("Use a signed 64-bit integer for the simulation seed.", error);
        }
    }

    @DeleteMapping("/simulations/{simulationId}")
    public ResponseEntity<Void> close(@PathVariable UUID simulationId) {
        sessions.close(simulationId);
        return ResponseEntity.noContent().build();
    }

    public record LoadRequest(@NotNull UUID planId) {}

    public record CommandRequest(@NotNull String command, Integer speed, Preset preset, String seed,
                                 Type forcedIncident) {}
}
