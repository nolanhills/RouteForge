package com.routeforge.optimization;

import com.routeforge.domain.routing.DriverRoute;
import com.routeforge.domain.routing.TravelCost;
import com.routeforge.domain.routing.TravelMatrix;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RouteEvaluatorTest {
    private static final UUID DEPOT = new UUID(0, 1);
    private static final UUID A = new UUID(0, 2);
    private static final UUID B = new UUID(0, 3);
    private static final UUID DRIVER = new UUID(0, 4);

    private final RouteEvaluator evaluator = new RouteEvaluator();
    private final TravelMatrix matrix = new TravelMatrix(List.of(DEPOT, A, B), new TravelCost[][]{
            {cost(0, 0), cost(4, 800), cost(13, 2000)},
            {cost(11, 1600), cost(0, 0), cost(5, 900)},
            {cost(6, 1200), cost(9, 1400), cost(0, 0)}
    });

    @Test
    void totalsDrivingServiceAndReturnForAnOrderedRoute() {
        DriverRoute route = evaluator.evaluate(DRIVER, DEPOT, List.of(A, B), matrix);

        assertEquals(DRIVER, route.driverId());
        assertEquals(DEPOT, route.depotId());
        assertEquals(List.of(A, B), route.stopIds());
        assertEquals(cost(15, 2900), route.driving());
        assertEquals(Duration.ofMinutes(6), route.serviceTime());
        assertEquals(Duration.ofMinutes(21), route.estimatedFinishTime());
    }

    @Test
    void reversingStopsUsesTheOppositeDirectedLegs() {
        DriverRoute reversed = evaluator.evaluate(DRIVER, DEPOT, List.of(B, A), matrix);

        assertEquals(cost(33, 5000), reversed.driving());
        assertEquals(Duration.ofMinutes(39), reversed.estimatedFinishTime());
    }

    @Test
    void emptyRouteHasNoDrivingServiceOrReturnLeg() {
        TravelMatrix depotOnly = new TravelMatrix(List.of(DEPOT), new TravelCost[][]{{cost(0, 0)}});

        DriverRoute route = evaluator.evaluate(DRIVER, DEPOT, List.of(), depotOnly);

        assertEquals(List.of(), route.stopIds());
        assertEquals(cost(0, 0), route.driving());
        assertEquals(Duration.ZERO, route.serviceTime());
        assertEquals(Duration.ZERO, route.estimatedFinishTime());
    }

    @Test
    void rejectsUnknownStopsAndUnknownDepot() {
        UUID missing = new UUID(0, 5);

        assertThrows(IllegalArgumentException.class,
                () -> evaluator.evaluate(DRIVER, DEPOT, List.of(A, missing), matrix));
        assertThrows(IllegalArgumentException.class,
                () -> evaluator.evaluate(DRIVER, missing, List.of(), matrix));
    }

    @Test
    void rejectsRepeatingAStopOrTreatingTheDepotAsADelivery() {
        assertThrows(IllegalArgumentException.class,
                () -> evaluator.evaluate(DRIVER, DEPOT, List.of(A, A), matrix));
        assertThrows(IllegalArgumentException.class,
                () -> evaluator.evaluate(DRIVER, DEPOT, List.of(DEPOT), matrix));
    }

    private static TravelCost cost(long minutes, long meters) {
        return new TravelCost(Duration.ofMinutes(minutes), meters);
    }
}
