package com.routeforge.persistence.entity;

import com.routeforge.application.planning.SavedPlan;
import com.routeforge.domain.plan.PlanContent;
import com.routeforge.domain.routing.DriverRoute;
import com.routeforge.domain.routing.FleetRoutes;
import com.routeforge.optimization.OptimizationResult;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Entity
@Table(name = "saved_optimizations")
class SavedOptimizationEntity {
    @Id
    private UUID id;
    @Column(nullable = false)
    private long routingRevision;
    @Column(nullable = false, length = 120)
    private String matrixSource;
    private Instant matrixRetrievedAt;
    @Column(nullable = false)
    private Instant calculatedAt;
    @OneToMany(mappedBy = "optimization", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("sortOrder ASC")
    private List<SavedRouteEntity> routes = new ArrayList<>();

    protected SavedOptimizationEntity() {}

    SavedOptimizationEntity(long routingRevision, SavedPlan.Estimate estimate) {
        id = UUID.randomUUID();
        this.routingRevision = routingRevision;
        matrixSource = estimate.matrixSource();
        matrixRetrievedAt = estimate.matrixRetrievedAt();
        calculatedAt = estimate.calculatedAt();
        addRoutes(estimate.result().baseline(), false);
        addRoutes(estimate.result().heuristic(), true);
    }

    private void addRoutes(FleetRoutes fleet, boolean heuristic) {
        for (DriverRoute route : fleet.routes()) {
            routes.add(new SavedRouteEntity(this, route, heuristic, routes.size()));
        }
    }

    SavedPlan.Estimate toDomain(UUID depotId, long expectedRevision, PlanContent content) {
        if (routingRevision != expectedRevision || matrixSource == null || matrixSource.isBlank() || calculatedAt == null) {
            throw new IllegalStateException("Invalid saved optimization metadata");
        }
        FleetRoutes baseline = fleet(depotId, false);
        FleetRoutes heuristic = fleet(depotId, true);
        verifyAssignments(content, baseline);
        verifyAssignments(content, heuristic);
        return new SavedPlan.Estimate(matrixSource, matrixRetrievedAt, calculatedAt,
                new OptimizationResult(baseline, heuristic));
    }

    private FleetRoutes fleet(UUID depotId, boolean heuristic) {
        return new FleetRoutes(routes.stream().filter(route -> route.heuristic() == heuristic)
                .map(route -> route.toDomain(depotId)).toList());
    }

    private void verifyAssignments(PlanContent content, FleetRoutes fleet) {
        List<UUID> expectedDrivers = content.drivers().stream().map(PlanContent.Driver::id).toList();
        Set<UUID> remaining = new HashSet<>(content.stops().stream().map(PlanContent.Stop::id).toList());
        if (!expectedDrivers.equals(fleet.routes().stream().map(DriverRoute::driverId).toList())) {
            throw new IllegalStateException("Saved routes do not match the plan's drivers");
        }
        for (DriverRoute route : fleet.routes()) {
            for (UUID stop : route.stopIds()) {
                if (!remaining.remove(stop)) {
                    throw new IllegalStateException("Saved routes contain an unknown or repeated stop");
                }
            }
        }
        if (!remaining.isEmpty()) {
            throw new IllegalStateException("Saved routes omit one or more stops");
        }
    }
}
