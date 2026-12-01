package com.routeforge.optimization;

import com.routeforge.domain.routing.DriverAvailability;
import com.routeforge.domain.routing.TravelMatrix;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Validated input shared by the baseline and heuristic, in saved stop and driver order. */
record RoutingProblem(UUID depotId, List<UUID> stops, List<DriverAvailability> drivers, TravelMatrix matrix) {
    private static final int MAX_STOPS = 20;
    private static final int MAX_DRIVERS = 4;

    static RoutingProblem forPlanner(UUID depotId, List<UUID> stops, List<UUID> driverIds, TravelMatrix matrix) {
        if (stops.isEmpty() || driverIds.isEmpty()) {
            throw new IllegalArgumentException("Planner requires at least one delivery stop and one driver");
        }
        List<DriverAvailability> drivers = driverIds.stream()
                .map(driverId -> DriverAvailability.atDepot(driverId, depotId))
                .toList();
        return new RoutingProblem(depotId, stops, drivers, matrix);
    }

    RoutingProblem {
        Objects.requireNonNull(depotId, "Depot ID is required");
        Objects.requireNonNull(matrix, "Travel matrix is required");
        stops = List.copyOf(stops);
        drivers = List.copyOf(drivers);
        if (stops.size() > MAX_STOPS || drivers.size() > MAX_DRIVERS) {
            throw new IllegalArgumentException("At most " + MAX_STOPS + " stops and " + MAX_DRIVERS + " drivers are supported");
        }
        if (stops.contains(depotId) || new HashSet<>(stops).size() != stops.size()) {
            throw new IllegalArgumentException("Delivery stops must be unique and exclude the depot");
        }
        if (drivers.stream().map(DriverAvailability::driverId).distinct().count() != drivers.size()) {
            throw new IllegalArgumentException("Driver IDs must be unique");
        }

        drivers = drivers.stream().filter(DriverAvailability::available).toList();
        if (!stops.isEmpty() && drivers.isEmpty()) {
            throw new IllegalArgumentException("No available drivers for the remaining deliveries");
        }
        requireLocation(matrix, depotId);
        for (UUID stop : stops) {
            requireLocation(matrix, stop);
        }
        for (DriverAvailability driver : drivers) {
            requireLocation(matrix, driver.startLocationId());
        }
    }

    private static void requireLocation(TravelMatrix matrix, UUID locationId) {
        if (!matrix.containsLocation(locationId)) {
            throw new IllegalArgumentException("Location is missing from the travel matrix: " + locationId);
        }
    }
}
