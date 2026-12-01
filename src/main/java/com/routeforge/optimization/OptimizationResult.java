package com.routeforge.optimization;

import com.routeforge.domain.routing.FleetRoutes;

import java.util.Comparator;
import java.util.Objects;

/** The reference plan and the heuristic estimate. The proposal has no guarantee of global optimality. */
public record OptimizationResult(FleetRoutes baseline, FleetRoutes heuristic) {
    private static final Comparator<FleetRoutes> OBJECTIVES = Comparator.comparing(FleetRoutes::makespan)
            .thenComparing(FleetRoutes::totalDriveTime);

    public OptimizationResult {
        Objects.requireNonNull(baseline, "Baseline is required");
        Objects.requireNonNull(heuristic, "Heuristic result is required");
    }

    public boolean usesBaseline() {
        return OBJECTIVES.compare(heuristic, baseline) > 0;
    }

    public FleetRoutes proposed() {
        return usesBaseline() ? baseline : heuristic;
    }
}
