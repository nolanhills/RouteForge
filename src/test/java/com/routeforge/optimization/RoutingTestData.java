package com.routeforge.optimization;

import com.routeforge.domain.routing.TravelCost;
import com.routeforge.domain.routing.TravelMatrix;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

final class RoutingTestData {
    static final UUID DEPOT = new UUID(0, 0);

    private RoutingTestData() {}

    static List<UUID> ids(int first, int count) {
        return IntStream.range(first, first + count).mapToObj(id -> new UUID(0, id)).toList();
    }

    static TravelMatrix matrix(int[][] minutes) {
        TravelCost[][] costs = new TravelCost[minutes.length][];
        for (int origin = 0; origin < minutes.length; origin++) {
            costs[origin] = new TravelCost[minutes[origin].length];
            for (int destination = 0; destination < minutes[origin].length; destination++) {
                int time = minutes[origin][destination];
                costs[origin][destination] = new TravelCost(Duration.ofMinutes(time), time * 100L);
            }
        }
        return new TravelMatrix(ids(0, minutes.length), costs);
    }
}
