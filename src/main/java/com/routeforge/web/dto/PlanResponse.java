package com.routeforge.web.dto;

import com.routeforge.application.planning.SavedPlan;
import com.routeforge.domain.routing.DriverRoute;
import com.routeforge.domain.routing.FleetRoutes;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record PlanResponse(UUID id, String name, UUID depotId, PlanRequest.Address depot,
                           List<PlanRequest.Driver> drivers, List<PlanRequest.Stop> stops,
                           long routingRevision, Instant createdAt, Instant updatedAt, Estimate optimization) {

    public static PlanResponse from(SavedPlan plan) {
        var content = plan.content();
        return new PlanResponse(plan.id(), content.name(), plan.depotId(), PlanRequest.Address.from(content.depot()),
                content.drivers().stream().map(driver -> new PlanRequest.Driver(driver.id(), driver.name())).toList(),
                content.stops().stream()
                        .map(stop -> new PlanRequest.Stop(stop.id(), PlanRequest.Address.from(stop.location()), stop.label()))
                        .toList(),
                plan.routingRevision(), plan.createdAt(), plan.updatedAt(),
                plan.optimization() == null ? null : Estimate.from(plan.optimization()));
    }

    public record Estimate(String matrixSource, Instant matrixRetrievedAt, Instant calculatedAt, boolean usesBaseline,
                           RouteSet baseline, RouteSet heuristic, RouteSet proposed) {
        static Estimate from(SavedPlan.Estimate estimate) {
            var result = estimate.result();
            RouteSet baseline = RouteSet.from(result.baseline());
            RouteSet heuristic = RouteSet.from(result.heuristic());
            boolean usesBaseline = result.usesBaseline();
            return new Estimate(estimate.matrixSource(), estimate.matrixRetrievedAt(), estimate.calculatedAt(),
                    usesBaseline, baseline, heuristic, usesBaseline ? baseline : heuristic);
        }
    }

    public record RouteSet(long makespanMillis, long totalDriveMillis, long totalDistanceMeters, List<Route> routes) {
        static RouteSet from(FleetRoutes fleet) {
            return new RouteSet(fleet.makespan().toMillis(), fleet.totalDriveTime().toMillis(),
                    fleet.totalDistanceMeters(), fleet.routes().stream().map(Route::from).toList());
        }
    }

    public record Route(UUID driverId, List<UUID> stopIds, long driveMillis, long distanceMeters,
                        long serviceMillis, long finishMillis) {
        static Route from(DriverRoute route) {
            return new Route(route.driverId(), route.stopIds(), route.driving().driveTime().toMillis(),
                    route.driving().distanceMeters(), route.serviceTime().toMillis(), route.estimatedFinishTime().toMillis());
        }
    }
}
