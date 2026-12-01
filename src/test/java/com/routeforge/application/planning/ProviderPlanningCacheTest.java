package com.routeforge.application.planning;

import com.routeforge.domain.plan.PlanAddress;
import com.routeforge.domain.plan.PlanContent;
import com.routeforge.domain.routing.TravelCost;
import com.routeforge.domain.routing.TravelMatrix;
import com.routeforge.optimization.RouteOptimizer;
import com.routeforge.provider.GeoPoint;
import com.routeforge.provider.GeographyProvider;
import com.routeforge.provider.RoutingLocation;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProviderPlanningCacheTest {
    @Test
    void permittedReuseAvoidsRepeatingAnIdenticalMatrixOrDirectionsRequest() {
        UUID planId = UUID.randomUUID();
        UUID depotId = UUID.randomUUID();
        UUID stopId = UUID.randomUUID();
        UUID driverId = UUID.randomUUID();
        GeoPoint depot = new GeoPoint(42.1, -71.2);
        GeoPoint stop = new GeoPoint(42.15, -71.25);
        var content = new PlanContent("Sample", address(depot, "Depot"),
                List.of(new PlanContent.Driver(driverId, "Jo")),
                List.of(new PlanContent.Stop(stopId, address(stop, "Destination"), null)));
        var plan = new SavedPlan(planId, depotId, content, 0, Instant.EPOCH, Instant.EPOCH, null);
        var cost = new TravelCost(Duration.ofMinutes(3), 1_200);
        var zero = new TravelCost(Duration.ZERO, 0);
        var matrix = new TravelMatrix(List.of(depotId, stopId), new TravelCost[][]{{zero, cost}, {cost, zero}});
        var result = new RouteOptimizer().optimize(depotId, List.of(stopId), List.of(driverId), matrix);
        var saved = new SavedPlan(planId, depotId, content, 0, Instant.EPOCH, Instant.EPOCH,
                new SavedPlan.Estimate("fixture", Instant.EPOCH, Instant.EPOCH, result));

        var provider = mock(GeographyProvider.class);
        var locations = List.of(new RoutingLocation(depotId, depot), new RoutingLocation(stopId, stop));
        var waypoints = List.of(depot, stop, depot);
        var roadLine = List.of(depot, new GeoPoint(42.12, -71.22), stop, depot);
        when(provider.configured()).thenReturn(true);
        when(provider.name()).thenReturn("fixture");
        when(provider.matrix(locations)).thenReturn(matrix);
        when(provider.directions(waypoints)).thenReturn(roadLine);
        var plans = mock(PlanService.class);
        when(plans.get(planId)).thenReturn(plan, saved);
        when(plans.calculate(plan, matrix)).thenReturn(result);
        when(plans.calculate(saved, matrix)).thenReturn(result);
        when(plans.savePreparedOptimization(eq(planId), eq(0L), eq(result), eq("fixture"), any(Instant.class)))
                .thenReturn(saved);
        var service = new ProviderPlanningService(plans, provider, true);

        assertEquals(roadLine, service.optimize(planId, 0).geometry().getFirst().coordinates());
        assertEquals(roadLine, service.optimize(planId, 0).geometry().getFirst().coordinates());
        assertEquals(roadLine, service.savedGeometry(planId, 0, Instant.EPOCH).getFirst().coordinates());
        verify(provider).matrix(locations);
        verify(provider).directions(waypoints);
    }

    private static PlanAddress address(GeoPoint point, String name) {
        return new PlanAddress(name, point.latitude(), point.longitude(), "fixture", name);
    }
}
