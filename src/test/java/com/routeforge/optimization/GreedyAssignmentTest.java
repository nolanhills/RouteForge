package com.routeforge.optimization;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static com.routeforge.optimization.RoutingTestData.DEPOT;
import static com.routeforge.optimization.RoutingTestData.ids;
import static com.routeforge.optimization.RoutingTestData.matrix;
import static org.junit.jupiter.api.Assertions.assertEquals;

class GreedyAssignmentTest {
    private static final List<UUID> STOPS = ids(1, 3);
    private static final List<UUID> DRIVERS = ids(10, 2);
    private final GreedyAssignment greedy = new GreedyAssignment();

    @Test
    void startsWithLongestRoundTripsAndReplacesTheOldReturnLegWhenAppending() {
        var matrix = matrix(new int[][]{
                {0, 4, 10, 6},
                {4, 0, 16, 16},
                {25, 1, 0, 20},
                {6, 10, 20, 0}
        });
        var problem = RoutingProblem.forPlanner(DEPOT, STOPS, DRIVERS, matrix);

        assertEquals(List.of(STOPS.subList(0, 2), List.of(STOPS.getLast())), greedy.assign(problem, true));
    }

    @Test
    void includesAlreadyAssignedServiceTimeWhenComparingDriverWorkloads() {
        var matrix = matrix(new int[][]{
                {0, 3, 8, 10},
                {3, 0, 20, 20},
                {20, 20, 0, 1},
                {10, 1, 20, 0}
        });
        var problem = RoutingProblem.forPlanner(DEPOT, STOPS, DRIVERS, matrix);

        // Via stop 2, driver 1 would drive nine minutes to stop 3 but would have two services.
        // Driver 2 drives ten minutes to stop 3 and has only one service.
        assertEquals(List.of(List.of(STOPS.get(1)), List.of(STOPS.getFirst(), STOPS.getLast())),
                greedy.assign(problem, true));
    }

    @Test
    void usesSavedOrderOnTiesAndReservesEnoughStopsForAllPlannerDrivers() {
        var matrix = matrix(new int[][]{
                {0, 10, 10, 1},
                {10, 0, 1, 1},
                {10, 1, 0, 1},
                {19, 1, 1, 0}
        });
        List<UUID> stops = STOPS.reversed();
        var problem = RoutingProblem.forPlanner(DEPOT, stops, DRIVERS.reversed(), matrix);

        assertEquals(List.of(stops.subList(0, 2), List.of(stops.getLast())), greedy.assign(problem, true));
    }
}
