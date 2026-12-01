package com.routeforge.optimization;

import com.routeforge.domain.routing.DriverRoute;
import com.routeforge.domain.routing.TravelCost;
import com.routeforge.domain.routing.TravelMatrix;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Calculates metrics for an already ordered list of deliveries. */
public final class RouteEvaluator {
    private static final Duration SERVICE_PER_STOP = Duration.ofMinutes(3);

    public DriverRoute evaluate(UUID driverId, UUID depotId, List<UUID> orderedStopIds, TravelMatrix matrix) {
        Objects.requireNonNull(driverId, "Driver ID is required");
        Objects.requireNonNull(depotId, "Depot ID is required");
        Objects.requireNonNull(matrix, "Travel matrix is required");
        List<UUID> stops = List.copyOf(orderedStopIds);
        if (!matrix.containsLocation(depotId)) {
            throw new IllegalArgumentException("Depot is missing from the travel matrix: " + depotId);
        }
        if (stops.contains(depotId) || new HashSet<>(stops).size() != stops.size()) {
            throw new IllegalArgumentException("Delivery stops must be unique and exclude the depot");
        }

        Duration driveTime = Duration.ZERO;
        long distanceMeters = 0;
        UUID previous = depotId;
        for (UUID stop : stops) {
            TravelCost leg = matrix.cost(previous, stop);
            driveTime = driveTime.plus(leg.driveTime());
            distanceMeters = Math.addExact(distanceMeters, leg.distanceMeters());
            previous = stop;
        }
        if (!stops.isEmpty()) {
            TravelCost returnLeg = matrix.cost(previous, depotId);
            driveTime = driveTime.plus(returnLeg.driveTime());
            distanceMeters = Math.addExact(distanceMeters, returnLeg.distanceMeters());
        }

        return new DriverRoute(driverId, depotId, stops, new TravelCost(driveTime, distanceMeters),
                SERVICE_PER_STOP.multipliedBy(stops.size()));
    }
}
