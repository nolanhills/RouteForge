package com.routeforge.optimization;

import com.routeforge.domain.routing.TravelCost;
import com.routeforge.domain.routing.TravelMatrix;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static com.routeforge.optimization.RoutingTestData.DEPOT;
import static com.routeforge.optimization.RoutingTestData.ids;
import static com.routeforge.optimization.RoutingTestData.matrix;
import static org.junit.jupiter.api.Assertions.assertEquals;

class NearestNeighborTest {
    private final NearestNeighbor nearestNeighbor = new NearestNeighbor();

    @Test
    void usesOutgoingTravelTimeFromTheActualStartAndEachSelectedStop() {
        var locations = ids(0, 4);
        var matrix = matrix(new int[][]{
                {0, 1, 3, 7},
                {10, 0, 1, 4},
                {10, 6, 0, 6},
                {4, 9, 2, 0}
        });

        assertEquals(List.of(locations.get(2), locations.get(1)),
                nearestNeighbor.sequence(locations.getLast(), locations.subList(1, 3), matrix));
    }

    @Test
    void ignoresDistanceAndBreaksEqualTimeTiesInSuppliedOrder() {
        var locations = ids(0, 3);
        var zero = cost(0, 0);
        var near = cost(3, 10);
        var far = cost(3, 1000);
        var matrix = new TravelMatrix(locations, new TravelCost[][]{
                {zero, near, far}, {near, zero, near}, {far, near, zero}
        });
        var savedOrder = locations.subList(1, 3).reversed();

        assertEquals(savedOrder, nearestNeighbor.sequence(DEPOT, savedOrder, matrix));
    }

    private static TravelCost cost(int minutes, long meters) {
        return new TravelCost(Duration.ofMinutes(minutes), meters);
    }
}
