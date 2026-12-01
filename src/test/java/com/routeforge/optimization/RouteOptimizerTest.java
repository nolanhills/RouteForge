package com.routeforge.optimization;

import com.routeforge.domain.routing.DriverAvailability;
import com.routeforge.domain.routing.DriverRoute;
import com.routeforge.domain.routing.FleetRoutes;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static com.routeforge.optimization.RoutingTestData.DEPOT;
import static com.routeforge.optimization.RoutingTestData.ids;
import static com.routeforge.optimization.RoutingTestData.matrix;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RouteOptimizerTest {
    private static final List<UUID> FOUR_STOPS = ids(1, 4);
    private static final List<UUID> TWO_DRIVERS = ids(30, 2);
    private final RouteOptimizer optimizer = new RouteOptimizer();

    @Test
    void producesAHeuristicRouteImprovedBeyondNearestNeighbor() {
        var matrix = matrix(new int[][]{
                {0, 13, 14, 9, 14},
                {1, 0, 9, 4, 5},
                {8, 5, 0, 2, 3},
                {8, 12, 3, 0, 6},
                {5, 11, 4, 3, 0}
        });
        List<UUID> route = List.of(FOUR_STOPS.get(2), FOUR_STOPS.get(3), FOUR_STOPS.get(1), FOUR_STOPS.getFirst());
        List<UUID> drivers = List.of(TWO_DRIVERS.getFirst());

        OptimizationResult result = optimizer.optimize(DEPOT, FOUR_STOPS, drivers, matrix);

        assertEquals(new RoundRobinBaseline().calculate(DEPOT, FOUR_STOPS, drivers, matrix), result.baseline());
        assertEquals(Duration.ofMinutes(35), result.baseline().totalDriveTime());
        assertEquals(Duration.ofMinutes(25), result.heuristic().totalDriveTime());
        assertEquals(Duration.ofMinutes(37), result.proposed().makespan());
        assertEquals(route, result.proposed().routes().getFirst().stopIds());
        assertFalse(result.usesBaseline());
    }

    @Test
    void keepsTheBaselineWhenTheHeuristicDrivesLessButFinishesLater() {
        var matrix = matrix(new int[][]{
                {0, 8, 11, 7, 11},
                {9, 0, 10, 5, 5},
                {8, 8, 0, 1, 5},
                {12, 12, 9, 0, 1},
                {4, 7, 12, 11, 0}
        });

        OptimizationResult result = optimizer.optimize(DEPOT, FOUR_STOPS, TWO_DRIVERS, matrix);

        assertEquals(Duration.ofMinutes(31), result.baseline().makespan());
        assertEquals(Duration.ofMinutes(32), result.heuristic().makespan());
        assertEquals(Duration.ofMinutes(45), result.baseline().totalDriveTime());
        assertEquals(Duration.ofMinutes(38), result.heuristic().totalDriveTime());
        assertTrue(result.usesBaseline());
        assertEquals(result.baseline(), result.proposed());
    }

    @Test
    void keepsTheBaselineWhenMakespanTiesAndTheHeuristicDrivesMore() {
        var matrix = matrix(new int[][]{
                {0, 4, 8, 1, 11},
                {2, 0, 12, 1, 11},
                {10, 2, 0, 11, 4},
                {2, 6, 11, 0, 1},
                {4, 3, 4, 12, 0}
        });

        OptimizationResult result = optimizer.optimize(DEPOT, FOUR_STOPS, TWO_DRIVERS, matrix);

        assertEquals(Duration.ofMinutes(22), result.baseline().makespan());
        assertEquals(result.baseline().makespan(), result.heuristic().makespan());
        assertEquals(Duration.ofMinutes(23), result.baseline().totalDriveTime());
        assertEquals(Duration.ofMinutes(28), result.heuristic().totalDriveTime());
        assertTrue(result.usesBaseline());
        assertEquals(result.baseline(), result.proposed());
    }

    @Test
    void selectsTheHeuristicWhenMakespanTiesAndTheHeuristicDrivesLess() {
        var matrix = matrix(new int[][]{
                {0, 5, 12, 8, 4},
                {10, 0, 1, 7, 3},
                {6, 1, 0, 1, 5},
                {7, 3, 1, 0, 9},
                {2, 8, 5, 11, 0}
        });

        OptimizationResult result = optimizer.optimize(DEPOT, FOUR_STOPS, TWO_DRIVERS, matrix);

        assertEquals(Duration.ofMinutes(25), result.baseline().makespan());
        assertEquals(result.baseline().makespan(), result.heuristic().makespan());
        assertEquals(Duration.ofMinutes(38), result.baseline().totalDriveTime());
        assertEquals(Duration.ofMinutes(34), result.proposed().totalDriveTime());
        assertFalse(result.usesBaseline());
    }

    @Test
    void plansRemainingWorkFromActualDriverLocationsAndAvailability() {
        var matrix = matrix(new int[][]{
                {0, 1, 2, 12},
                {4, 0, 4, 20},
                {6, 9, 0, 15},
                {8, 2, 3, 0}
        });
        List<UUID> remaining = ids(1, 2);
        UUID completedStop = new UUID(0, 3);
        var laterAtDepot = new DriverAvailability(TWO_DRIVERS.getFirst(), DEPOT, Duration.ofMinutes(18), true);
        var fromCompleted = new DriverAvailability(TWO_DRIVERS.getLast(), completedStop, Duration.ofMinutes(3), true);
        var unavailable = new DriverAvailability(new UUID(0, 32), new UUID(0, 99), Duration.ZERO, false);

        OptimizationResult result = optimizer.optimizeRemaining(DEPOT, remaining,
                List.of(laterAtDepot, unavailable, fromCompleted), matrix);

        assertEquals(Duration.ofMinutes(26), result.baseline().makespan());
        assertEquals(Duration.ofMinutes(21), result.proposed().makespan());
        assertEquals(TWO_DRIVERS, result.proposed().routes().stream().map(DriverRoute::driverId).toList());
        assertEquals(List.of(), result.proposed().routes().getFirst().stopIds());
        var route = result.proposed().routes().getLast();
        assertEquals(completedStop, route.startLocationId());
        assertEquals(remaining, route.stopIds());
        assertEquals(Duration.ofMinutes(12), route.driving().driveTime());
        assertEquals(Duration.ofMinutes(6), route.serviceTime());
        assertEquals(Duration.ofMinutes(21), route.estimatedFinishTime());
    }

    @Test
    void returnsDriversToTheDepotEvenWhenThereAreNoRemainingDeliveries() {
        var away = new UUID(0, 1);
        var matrix = matrix(new int[][]{{0, 2}, {5, 0}});
        var driver = new DriverAvailability(TWO_DRIVERS.getFirst(), away, Duration.ofMinutes(4), true);

        FleetRoutes routes = optimizer.optimizeRemaining(DEPOT, List.of(), List.of(driver), matrix).proposed();

        assertEquals(List.of(), routes.routes().getFirst().stopIds());
        assertEquals(Duration.ofMinutes(5), routes.totalDriveTime());
        assertEquals(Duration.ofMinutes(9), routes.makespan());
    }

    @Test
    void returnsEmptyRoutesForExcessPlannerDriversInSavedOrder() {
        var matrix = matrix(new int[][]{{0, 2}, {5, 0}});
        List<UUID> drivers = ids(30, 4).reversed();
        List<UUID> stops = List.of(FOUR_STOPS.getFirst());

        OptimizationResult result = optimizer.optimize(DEPOT, stops, drivers, matrix);

        assertEquals(drivers, result.proposed().routes().stream().map(DriverRoute::driverId).toList());
        assertEquals(List.of(stops, List.of(), List.of(), List.of()),
                result.proposed().routes().stream().map(DriverRoute::stopIds).toList());
        assertEquals(Duration.ofMinutes(10), result.proposed().makespan());
        assertFalse(result.usesBaseline());
    }

    @Test
    void rejectsRemainingWorkWithoutAnAvailableDriverAndMissingMatrixLocations() {
        var matrix = matrix(new int[][]{{0, 2}, {5, 0}});
        var unavailable = new DriverAvailability(TWO_DRIVERS.getFirst(), DEPOT, Duration.ZERO, false);
        var unknownStart = new DriverAvailability(TWO_DRIVERS.getFirst(), FOUR_STOPS.getLast(), Duration.ZERO, true);

        var error = assertThrows(IllegalArgumentException.class, () -> optimizer.optimizeRemaining(DEPOT,
                List.of(FOUR_STOPS.getFirst()), List.of(unavailable), matrix));
        assertTrue(error.getMessage().contains("No available drivers"));
        assertThrows(IllegalArgumentException.class, () -> optimizer.optimizeRemaining(DEPOT,
                List.of(FOUR_STOPS.getFirst()), List.of(unknownStart), matrix));
        assertThrows(IllegalArgumentException.class, () -> optimizer.optimize(DEPOT, FOUR_STOPS, TWO_DRIVERS, matrix));
    }

    @Test
    void optimizesTwentyStopsAndFourDriversWithinTheSrsPerformanceTarget() {
        List<UUID> stops = ids(1, 20).reversed();
        List<UUID> drivers = ids(30, 4);
        int[][] minutes = new int[21][21];
        for (int origin = 0; origin < minutes.length; origin++) {
            for (int destination = 0; destination < minutes.length; destination++) {
                minutes[origin][destination] = origin == destination ? 0
                        : 1 + (origin * 37 + destination * 41 + origin * destination * 11) % 97;
            }
        }
        var matrix = matrix(minutes);

        long start = System.nanoTime();
        OptimizationResult result = optimizer.optimize(DEPOT, stops, drivers, matrix);
        FleetRoutes proposed = result.proposed();
        long first = System.nanoTime() - start;
        assertEquals(4, result.heuristic().routes().size());
        assertTrue(result.heuristic().routes().stream().noneMatch(route -> route.stopIds().isEmpty()));
        for (FleetRoutes fleet : List.of(result.baseline(), result.heuristic(), proposed)) {
            assertEquals(stops.reversed(), fleet.routes().stream().flatMap(route -> route.stopIds().stream()).sorted().toList());
        }
        assertTrue(proposed.makespan().compareTo(result.baseline().makespan()) <= 0);
        if (proposed.makespan().equals(result.baseline().makespan())) {
            assertTrue(proposed.totalDriveTime().compareTo(result.baseline().totalDriveTime()) <= 0);
        }

        int repeatCount = 20;
        long longest = first;
        long total = 0;
        for (int i = 0; i < repeatCount; i++) {
            start = System.nanoTime();
            OptimizationResult repeated = optimizer.optimize(DEPOT, stops, drivers, matrix);
            FleetRoutes repeatedProposal = repeated.proposed();
            long elapsed = System.nanoTime() - start;
            longest = Math.max(longest, elapsed);
            total += elapsed;
            assertEquals(result, repeated);
            assertEquals(proposed, repeatedProposal);
        }
        System.out.printf(Locale.ROOT, "20 stops / 4 drivers: first %.3f ms, mean %.3f ms (%d repeats), max %.3f ms%n",
                first / 1_000_000.0, total / (repeatCount * 1_000_000.0), repeatCount, longest / 1_000_000.0);
        assertTrue(longest < Duration.ofSeconds(3).toNanos(), "In-memory optimization exceeded three seconds");
    }
}
