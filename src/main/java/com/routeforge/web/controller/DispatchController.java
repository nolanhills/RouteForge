package com.routeforge.web.controller;

import com.routeforge.application.dispatch.DispatchScenarios;
import com.routeforge.application.dispatch.DispatchSessions;
import com.routeforge.application.dispatch.DispatchSessions.Command;
import com.routeforge.application.dispatch.DispatchSessions.CommandOptions;
import com.routeforge.domain.plan.PlanContent;
import com.routeforge.optimization.DynamicOptimizer.Mode;
import com.routeforge.simulation.DispatchOptimization;
import com.routeforge.simulation.DispatchSimulation.Action;
import com.routeforge.simulation.DispatchSimulation.Preview;
import com.routeforge.simulation.DispatchSimulation.PreviewRequest;
import com.routeforge.simulation.DispatchSimulation.Snapshot;
import com.routeforge.simulation.IncidentConfig.Preset;
import com.routeforge.simulation.IncidentEngine.Type;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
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
                .body(sessions.command(simulationId, command, new CommandOptions(request.speed(), request.preset(),
                        parseSeed(request.seed()), request.forcedIncident(), request.forcedIncidentDriverId(),
                        request.revision(), request.incidentId())));
    }

    @PostMapping("/simulations/{simulationId}/interventions/preview")
    public ResponseEntity<Preview> preview(@PathVariable UUID simulationId,
                                           @Valid @RequestBody InterventionRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(sessions.preview(simulationId, new PreviewRequest(request.action(), request.revision(),
                        request.sourceDriverId(), request.receivingDriverId(), request.deliveryIds())));
    }

    @PostMapping("/simulations/{simulationId}/interventions/confirm")
    public ResponseEntity<Snapshot> confirm(@PathVariable UUID simulationId,
                                            @Valid @RequestBody PreviewDecision request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(sessions.confirm(simulationId, request.previewId(), request.revision()));
    }

    @PostMapping("/simulations/{simulationId}/interventions/optimization")
    public ResponseEntity<DispatchOptimization.Preview> optimize(@PathVariable UUID simulationId,
                                                                @Valid @RequestBody OptimizationRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(sessions.optimize(simulationId, request.mode(), request.revision()));
    }

    @PostMapping("/simulations/{simulationId}/interventions/cancel")
    public ResponseEntity<Snapshot> cancel(@PathVariable UUID simulationId,
                                           @Valid @RequestBody PreviewDecision request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(sessions.cancel(simulationId, request.previewId(), request.revision()));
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
                                 Type forcedIncident, UUID forcedIncidentDriverId, @PositiveOrZero Long revision,
                                 @Positive Integer incidentId) {}

    public record InterventionRequest(@NotNull Action action, @NotNull @PositiveOrZero Long revision,
                                      UUID sourceDriverId, UUID receivingDriverId,
                                      @Size(max = PlanContent.MAX_STOPS) List<@NotNull UUID> deliveryIds) {}

    public record PreviewDecision(@NotNull UUID previewId, @NotNull @PositiveOrZero Long revision) {}

    public record OptimizationRequest(@NotNull Mode mode, @NotNull @PositiveOrZero Long revision) {}
}
