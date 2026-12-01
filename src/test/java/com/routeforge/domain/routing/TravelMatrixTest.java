package com.routeforge.domain.routing;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TravelMatrixTest {
    private static final UUID DEPOT = new UUID(0, 1);
    private static final UUID STOP = new UUID(0, 2);
    private static final TravelCost ZERO = new TravelCost(Duration.ZERO, 0);
    private static final TravelCost LEG = new TravelCost(Duration.ofSeconds(41), 260);

    @Test
    void rejectsRaggedMatrix() {
        assertThrows(IllegalArgumentException.class, () -> new TravelMatrix(List.of(DEPOT, STOP),
                new TravelCost[][]{{ZERO}, {LEG, ZERO}}));
    }

    @Test
    void rejectsMissingDirectedLegEvenWhenReverseExists() {
        var error = assertThrows(IllegalArgumentException.class, () -> new TravelMatrix(List.of(DEPOT, STOP),
                new TravelCost[][]{{ZERO, LEG}, {null, ZERO}}));

        assertTrue(error.getMessage().contains("from " + STOP + " to " + DEPOT));
    }

    @Test
    void rejectsDuplicateLocationsAndNegativeCosts() {
        assertThrows(IllegalArgumentException.class, () -> new TravelMatrix(List.of(DEPOT, DEPOT),
                new TravelCost[][]{{ZERO, LEG}, {LEG, ZERO}}));
        assertThrows(IllegalArgumentException.class, () -> new TravelCost(Duration.ofSeconds(-1), 0));
        assertThrows(IllegalArgumentException.class, () -> new TravelCost(Duration.ZERO, -1));
    }

    @Test
    void keepsTheOriginalCostsWhenCallerChangesTheInputArray() {
        TravelCost[][] costs = {{ZERO, LEG}, {LEG, ZERO}};
        TravelMatrix matrix = new TravelMatrix(List.of(DEPOT, STOP), costs);

        costs[0][1] = ZERO;

        assertEquals(LEG, matrix.cost(DEPOT, STOP));
    }
}
