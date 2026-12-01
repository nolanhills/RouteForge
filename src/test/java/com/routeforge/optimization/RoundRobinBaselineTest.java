package com.routeforge.optimization;

import com.routeforge.domain.routing.DriverRoute;
import com.routeforge.domain.routing.FleetRoutes;
import com.routeforge.domain.routing.TravelCost;
import com.routeforge.domain.routing.TravelMatrix;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RoundRobinBaselineTest {
    private static final UUID DEPOT = new UUID(0, 1);
    private static final UUID A = new UUID(0, 2);
    private static final UUID B = new UUID(0, 3);
    private static final UUID C = new UUID(0, 4);
    private static final UUID FIRST_DRIVER = new UUID(0, 10);
    private static final UUID SECOND_DRIVER = new UUID(0, 5);

    private final RoundRobinBaseline baseline = new RoundRobinBaseline();
    private final TravelMatrix matrix = new TravelMatrix(List.of(DEPOT, A, B, C), new TravelCost[][]{
            {cost(0), cost(7), cost(9), cost(4)},
            {cost(13), cost(0), cost(8), cost(2)},
            {cost(6), cost(7), cost(0), cost(12)},
            {cost(11), cost(6), cost(5), cost(0)}
    });

    @Test
    void followsSavedStopAndDriverOrderAndCalculatesFleetMetrics() {
        List<UUID> stops = List.of(C, A, B);
        List<UUID> drivers = List.of(FIRST_DRIVER, SECOND_DRIVER);

        FleetRoutes result = baseline.calculate(DEPOT, stops, drivers, matrix);

        assertEquals(drivers, result.routes().stream().map(DriverRoute::driverId).toList());
        assertEquals(List.of(List.of(C, B), List.of(A)),
                result.routes().stream().map(DriverRoute::stopIds).toList());
        assertEquals(Duration.ofMinutes(23), result.makespan());
        assertEquals(Duration.ofMinutes(35), result.totalDriveTime());
        assertEquals(3500, result.totalDistanceMeters());
        assertEquals(result, baseline.calculate(DEPOT, stops, drivers, matrix));
    }

    @Test
    void returnsAnExplicitEmptyRouteForADriverWithoutStops() {
        FleetRoutes result = baseline.calculate(DEPOT, List.of(A), List.of(FIRST_DRIVER, SECOND_DRIVER), matrix);

        assertEquals(2, result.routes().size());
        DriverRoute idleDriver = result.routes().get(1);
        assertEquals(SECOND_DRIVER, idleDriver.driverId());
        assertEquals(List.of(), idleDriver.stopIds());
        assertEquals(Duration.ZERO, idleDriver.estimatedFinishTime());
        assertEquals(Duration.ofMinutes(23), result.makespan());
    }

    @Test
    void assignsEveryStopExactlyOnceAtThePlannerLimits() {
        List<UUID> stops = ids(20, 20);
        List<UUID> drivers = ids(50, 4);
        List<UUID> locations = new ArrayList<>(stops);
        locations.addFirst(DEPOT);
        TravelCost[][] costs = new TravelCost[locations.size()][locations.size()];
        for (int origin = 0; origin < costs.length; origin++) {
            for (int destination = 0; destination < costs.length; destination++) {
                costs[origin][destination] = cost(origin == destination ? 0 : 1);
            }
        }

        FleetRoutes result = baseline.calculate(DEPOT, stops, drivers, new TravelMatrix(locations, costs));

        assertEquals(List.of(5, 5, 5, 5), result.routes().stream().map(route -> route.stopIds().size()).toList());
        assertEquals(stops, result.routes().stream().flatMap(route -> route.stopIds().stream()).sorted().toList());
    }

    @Test
    void rejectsDuplicateStopsEvenWhenTheyWouldBeAssignedToDifferentDrivers() {
        assertThrows(IllegalArgumentException.class,
                () -> baseline.calculate(DEPOT, List.of(A, A), List.of(FIRST_DRIVER, SECOND_DRIVER), matrix));
    }

    @Test
    void rejectsDuplicateDriversAndUnsupportedCounts() {
        assertThrows(IllegalArgumentException.class,
                () -> baseline.calculate(DEPOT, List.of(A), List.of(FIRST_DRIVER, FIRST_DRIVER), matrix));
        assertThrows(IllegalArgumentException.class,
                () -> baseline.calculate(DEPOT, List.of(A), List.of(), matrix));
        assertThrows(IllegalArgumentException.class,
                () -> baseline.calculate(DEPOT, List.of(A), ids(50, 5), matrix));
        assertThrows(IllegalArgumentException.class,
                () -> baseline.calculate(DEPOT, List.of(), List.of(FIRST_DRIVER), matrix));
        assertThrows(IllegalArgumentException.class,
                () -> baseline.calculate(DEPOT, ids(20, 21), List.of(FIRST_DRIVER), matrix));
    }

    private static List<UUID> ids(int start, int count) {
        return IntStream.range(start, start + count).mapToObj(id -> new UUID(0, id)).toList();
    }

    private static TravelCost cost(long minutes) {
        return new TravelCost(Duration.ofMinutes(minutes), minutes * 100);
    }
}
