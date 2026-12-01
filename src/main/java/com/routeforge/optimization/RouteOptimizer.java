package com.routeforge.optimization;

import com.routeforge.domain.routing.DriverAvailability;
import com.routeforge.domain.routing.DriverRoute;
import com.routeforge.domain.routing.FleetRoutes;
import com.routeforge.domain.routing.TravelMatrix;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Produces a Java heuristic estimate and compares it against a round-robin reference. */
public final class RouteOptimizer {
    private final RoundRobinBaseline baseline = new RoundRobinBaseline();
    private final GreedyAssignment greedy = new GreedyAssignment();
    private final NearestNeighbor nearestNeighbor = new NearestNeighbor();
    private final TwoOpt twoOpt = new TwoOpt();
    private final RouteEvaluator evaluator = new RouteEvaluator();

    /** Plans deliveries from the shared depot, using the supplied saved stop and driver order. */
    public OptimizationResult optimize(UUID depotId, List<UUID> stopIds, List<UUID> driverIds, TravelMatrix matrix) {
        return optimize(RoutingProblem.forPlanner(depotId, stopIds, driverIds, matrix), true);
    }

    /**
     * Plans only the supplied remaining deliveries. The caller supplies each driver's next eligible location
     * and availability relative to a common planning time. Completed or committed stops stay with the caller.
     */
    public OptimizationResult optimizeRemaining(UUID depotId, List<UUID> remainingStopIds,
                                                List<DriverAvailability> drivers, TravelMatrix matrix) {
        return optimize(new RoutingProblem(depotId, remainingStopIds, drivers, matrix), false);
    }

    private OptimizationResult optimize(RoutingProblem problem, boolean requireNonemptyRoutes) {
        FleetRoutes reference = baseline.calculate(problem);
        List<List<UUID>> assignments = greedy.assign(problem, requireNonemptyRoutes);
        List<DriverRoute> routes = new ArrayList<>(problem.drivers().size());
        for (int i = 0; i < problem.drivers().size(); i++) {
            DriverAvailability driver = problem.drivers().get(i);
            List<UUID> initial = nearestNeighbor.sequence(driver.startLocationId(), assignments.get(i), problem.matrix());
            List<UUID> improved = twoOpt.improve(driver.startLocationId(), problem.depotId(), initial, problem.matrix());
            routes.add(evaluator.evaluateFrom(driver, problem.depotId(), improved, problem.matrix()));
        }
        return new OptimizationResult(reference, new FleetRoutes(routes));
    }
}
