package com.routeforge.web.controller;

import com.routeforge.application.planning.ProviderPlanningService;
import com.routeforge.application.planning.ProviderPlanningService.DriverGeometry;
import com.routeforge.web.dto.PlanResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/plans/{id}")
public class ProviderPlanningController {
    private final ProviderPlanningService planning;

    public ProviderPlanningController(ProviderPlanningService planning) {
        this.planning = planning;
    }

    @PostMapping("/provider-optimization")
    public GeographicEstimateResponse optimize(@PathVariable UUID id, @Valid @RequestBody RoutingRevision request) {
        var estimate = planning.optimize(id, request.routingRevision());
        return new GeographicEstimateResponse(PlanResponse.from(estimate.plan()), estimate.geometry());
    }

    @GetMapping("/geometry")
    public List<DriverGeometry> geometry(@PathVariable UUID id, @RequestParam long routingRevision,
                                         @RequestParam(required = false) Instant calculatedAt) {
        if (routingRevision < 0) {
            throw new IllegalArgumentException("Routing revision must be nonnegative.");
        }
        return planning.savedGeometry(id, routingRevision, calculatedAt);
    }

    public record RoutingRevision(@NotNull @PositiveOrZero Long routingRevision) {}

    public record GeographicEstimateResponse(PlanResponse plan, List<DriverGeometry> geometry) {}
}
