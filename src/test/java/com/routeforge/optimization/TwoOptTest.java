package com.routeforge.optimization;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static com.routeforge.optimization.RoutingTestData.DEPOT;
import static com.routeforge.optimization.RoutingTestData.ids;
import static com.routeforge.optimization.RoutingTestData.matrix;
import static org.junit.jupiter.api.Assertions.assertEquals;

class TwoOptTest {
    private static final UUID DRIVER = new UUID(0, 10);
    private final TwoOpt twoOpt = new TwoOpt();
    private final RouteEvaluator evaluator = new RouteEvaluator();

    @Test
    void improvesAnAsymmetricRouteEvenWhenTheTwoBoundaryLegsGetWorse() {
        var stops = ids(1, 3);
        var matrix = matrix(new int[][]{
                {0, 1, 4, 99},
                {99, 0, 10, 2},
                {99, 1, 0, 1},
                {1, 99, 99, 0}
        });

        var improved = twoOpt.improve(DEPOT, DEPOT, stops, matrix);

        assertEquals(List.of(stops.get(1), stops.getFirst(), stops.getLast()), improved);
        assertEquals(Duration.ofMinutes(13), evaluator.evaluate(DRIVER, DEPOT, stops, matrix).driving().driveTime());
        assertEquals(Duration.ofMinutes(8), evaluator.evaluate(DRIVER, DEPOT, improved, matrix).driving().driveTime());
    }

    @Test
    void rejectsAReversalWithCheaperBoundariesButMoreExpensiveInternalLegs() {
        var stops = ids(1, 3);
        var matrix = matrix(new int[][]{
                {0, 4, 1, 99},
                {99, 0, 1, 1},
                {99, 10, 0, 2},
                {1, 99, 99, 0}
        });

        assertEquals(stops, twoOpt.improve(DEPOT, DEPOT, stops, matrix));
    }

    @Test
    void continuesPastTheFirstImprovementInASymmetricMatrix() {
        int[][] minutes = new int[6][6];
        for (int i = 0; i < minutes.length; i++) {
            for (int j = 0; j < minutes.length; j++) {
                minutes[i][j] = Math.abs(i - j);
            }
        }
        var matrix = matrix(minutes);
        var locations = ids(0, 6);
        var stops = List.of(locations.get(3), locations.get(1), locations.get(5), locations.get(2), locations.get(4));

        var improved = twoOpt.improve(DEPOT, DEPOT, stops, matrix);

        // On this line, the best single reversal takes 18 minutes down to 12. Reaching 10 requires another move.
        assertEquals(Duration.ofMinutes(18), evaluator.evaluate(DRIVER, DEPOT, stops, matrix).driving().driveTime());
        assertEquals(Duration.ofMinutes(10), evaluator.evaluate(DRIVER, DEPOT, improved, matrix).driving().driveTime());
        assertEquals(improved, twoOpt.improve(DEPOT, DEPOT, improved, matrix));
    }
}
