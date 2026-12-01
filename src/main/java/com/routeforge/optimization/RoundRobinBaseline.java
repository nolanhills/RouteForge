package com.routeforge.optimization;

import com.routeforge.domain.routing.DriverRoute;
import com.routeforge.domain.routing.FleetRoutes;
import com.routeforge.domain.routing.TravelMatrix;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/** Builds the Planner baseline from the saved stop and driver orders. */
public final class RoundRobinBaseline {
    private static final int MAX_STOPS = 20;
    private static final int MAX_DRIVERS = 4;

    private final RouteEvaluator evaluator = new RouteEvaluator();

    public FleetRoutes calculate(UUID depotId, List<UUID> stopIds, List<UUID> driverIds, TravelMatrix matrix) {
        List<UUID> stops = List.copyOf(stopIds);
        List<UUID> drivers = List.copyOf(driverIds);
        validateStopsAndDrivers(stops, drivers);

        List<List<UUID>> assignments = new ArrayList<>(drivers.size());
        for (int i = 0; i < drivers.size(); i++) {
            assignments.add(new ArrayList<>());
        }
        for (int i = 0; i < stops.size(); i++) {
            assignments.get(i % drivers.size()).add(stops.get(i));
        }

        List<DriverRoute> routes = new ArrayList<>(drivers.size());
        for (int i = 0; i < drivers.size(); i++) {
            routes.add(evaluator.evaluate(drivers.get(i), depotId, assignments.get(i), matrix));
        }
        return new FleetRoutes(routes);
    }

    private static void validateStopsAndDrivers(List<UUID> stops, List<UUID> drivers) {
        if (stops.isEmpty() || stops.size() > MAX_STOPS) {
            throw new IllegalArgumentException("Planner requires 1 to " + MAX_STOPS + " delivery stops");
        }
        if (drivers.isEmpty() || drivers.size() > MAX_DRIVERS) {
            throw new IllegalArgumentException("Planner requires 1 to " + MAX_DRIVERS + " drivers");
        }
        if (new HashSet<>(stops).size() != stops.size()) {
            throw new IllegalArgumentException("Delivery stop IDs must be unique");
        }
        if (new HashSet<>(drivers).size() != drivers.size()) {
            throw new IllegalArgumentException("Driver IDs must be unique");
        }
    }
}
