package com.routeforge.application.planning;

import com.routeforge.domain.plan.PlanContent;
import com.routeforge.optimization.OptimizationResult;

import java.time.Instant;
import java.util.UUID;

/** A stored plan and its current estimate, if one has been calculated for this revision. */
public record SavedPlan(UUID id, UUID depotId, PlanContent content, long routingRevision,
                        Instant createdAt, Instant updatedAt, Estimate optimization) {
    public record Estimate(String matrixSource, Instant matrixRetrievedAt, Instant calculatedAt,
                           OptimizationResult result) {}
}
