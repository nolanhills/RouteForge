package com.routeforge.domain.routing;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;

/** Evaluated routes in driver input order, with metrics for comparing fleet plans. */
public record FleetRoutes(List<DriverRoute> routes) {
    public FleetRoutes {
        routes = List.copyOf(routes);
    }

    public Duration makespan() {
        return routes.stream()
                .map(DriverRoute::estimatedFinishTime)
                .max(Comparator.naturalOrder())
                .orElse(Duration.ZERO);
    }

    public Duration totalDriveTime() {
        return routes.stream()
                .map(route -> route.driving().driveTime())
                .reduce(Duration.ZERO, Duration::plus);
    }

    public long totalDistanceMeters() {
        return routes.stream()
                .mapToLong(route -> route.driving().distanceMeters())
                .reduce(0, Math::addExact);
    }
}
