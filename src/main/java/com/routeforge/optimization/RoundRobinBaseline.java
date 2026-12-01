package com.routeforge.optimization;

import com.routeforge.domain.routing.DriverRoute;
import com.routeforge.domain.routing.FleetRoutes;
import com.routeforge.domain.routing.TravelMatrix;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Builds the Planner baseline from the saved stop and driver orders. */
public final class RoundRobinBaseline {
    private final RouteEvaluator evaluator = new RouteEvaluator();

    public FleetRoutes calculate(UUID depotId, List<UUID> stopIds, List<UUID> driverIds, TravelMatrix matrix) {
        return calculate(RoutingProblem.forPlanner(depotId, stopIds, driverIds, matrix));
    }

    FleetRoutes calculate(RoutingProblem problem) {
        int driverCount = problem.drivers().size();
        List<List<UUID>> assignments = new ArrayList<>(driverCount);
        for (int i = 0; i < driverCount; i++) {
            assignments.add(new ArrayList<>());
        }
        for (int i = 0; i < problem.stops().size(); i++) {
            assignments.get(i % driverCount).add(problem.stops().get(i));
        }

        List<DriverRoute> routes = new ArrayList<>(driverCount);
        for (int i = 0; i < driverCount; i++) {
            routes.add(evaluator.evaluateFrom(problem.drivers().get(i), problem.depotId(), assignments.get(i),
                    problem.matrix()));
        }
        return new FleetRoutes(routes);
    }
}
