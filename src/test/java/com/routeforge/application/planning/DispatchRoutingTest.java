package com.routeforge.application.planning;

import com.routeforge.domain.plan.PlanAddress;
import com.routeforge.domain.plan.PlanContent;
import com.routeforge.domain.routing.TravelCost;
import com.routeforge.domain.routing.TravelMatrix;
import com.routeforge.optimization.OptimizationResult;
import com.routeforge.optimization.RouteOptimizer;
import com.routeforge.provider.GeoPoint;
import com.routeforge.provider.GeographyException;
import com.routeforge.provider.GeographyProvider;
import com.routeforge.provider.GeographyProvider.RoadLeg;
import com.routeforge.provider.RoutingLocation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DispatchRoutingTest {
    private static final String PROVIDER = "fixture geography";
    private static final UUID PLAN_ID = UUID.randomUUID();
    private static final UUID DEPOT_ID = UUID.randomUUID();
    private static final UUID STOP_ID = UUID.randomUUID();
    private static final UUID DRIVER_ID = UUID.randomUUID();
    private static final UUID IDLE_DRIVER_ID = UUID.randomUUID();
    private static final GeoPoint DEPOT = new GeoPoint(40.43, -79.98);
    private static final GeoPoint STOP = new GeoPoint(40.44, -79.96);
    private static final GeoPoint OUTBOUND_CORNER = new GeoPoint(40.43, -79.96);
    private static final GeoPoint RETURN_CORNER = new GeoPoint(40.44, -79.98);
    private static final List<GeoPoint> WAYPOINTS = List.of(DEPOT, STOP, DEPOT);
    private static final List<RoutingLocation> LOCATIONS = List.of(new RoutingLocation(DEPOT_ID, DEPOT),
            new RoutingLocation(STOP_ID, STOP));
    private static final List<RoadLeg> ROAD_LEGS = List.of(
            new RoadLeg(cost(30_000, 700), List.of(DEPOT, OUTBOUND_CORNER, STOP)),
            new RoadLeg(cost(60_000, 300), List.of(STOP, RETURN_CORNER, DEPOT)));
    private static final TravelMatrix MATRIX = new TravelMatrix(List.of(DEPOT_ID, STOP_ID), new TravelCost[][]{
            {cost(0, 0), cost(70_000, 600)}, {cost(110_001, 601), cost(0, 0)}
    });
    private static final PlanContent CONTENT = new PlanContent("Pittsburgh lunch", address(DEPOT, "Depot"),
            List.of(new PlanContent.Driver(DRIVER_ID, "Lee"), new PlanContent.Driver(IDLE_DRIVER_ID, "Sam")),
            List.of(new PlanContent.Stop(STOP_ID, address(STOP, "Lunch delivery"), null)));
    private static final OptimizationResult RESULT = new RouteOptimizer().optimize(DEPOT_ID, List.of(STOP_ID),
            List.of(DRIVER_ID, IDLE_DRIVER_ID), MATRIX);

    private final PlanService plans = mock(PlanService.class);
    private final GeographyProvider provider = mock(GeographyProvider.class);

    @BeforeEach
    void configureProvider() {
        when(provider.configured()).thenReturn(true);
        when(provider.name()).thenReturn(PROVIDER);
    }

    @Test
    void preservesSavedTotalsWithoutAnOriginalMatrixAndPreparesOnlyAssignedDrivers() {
        var saved = saved(Instant.EPOCH);
        when(plans.get(PLAN_ID)).thenReturn(saved);
        when(provider.routeLegs(WAYPOINTS)).thenReturn(ROAD_LEGS);
        var service = new ProviderPlanningService(plans, provider, false);

        var routes = service.dispatchRoutes(saved);

        assertEquals(2, routes.size());
        assertEquals(DRIVER_ID, routes.getFirst().driverId());
        assertEquals(IDLE_DRIVER_ID, routes.getLast().driverId());
        assertEquals(List.of(), routes.getLast().legs());
        assertEquals(List.of(
                new ProviderPlanningService.DispatchLeg(STOP_ID, 60_000, 840, ROAD_LEGS.getFirst().coordinates()),
                new ProviderPlanningService.DispatchLeg(DEPOT_ID, 120_001, 361, ROAD_LEGS.getLast().coordinates())
        ), routes.getFirst().legs());
        verify(provider).routeLegs(WAYPOINTS);
        verify(provider, never()).matrix(anyList());
    }

    @Test
    void usesOriginalDirectedMatrixLegsWhenPermittedAndReusesPreparedRoadLines() {
        var plan = new SavedPlan(PLAN_ID, DEPOT_ID, CONTENT, 0, Instant.EPOCH, Instant.EPOCH, null);
        var line = List.of(DEPOT, OUTBOUND_CORNER, STOP, RETURN_CORNER, DEPOT);
        when(plans.get(PLAN_ID)).thenReturn(plan);
        when(plans.calculate(plan, MATRIX)).thenReturn(RESULT);
        when(plans.savePreparedOptimization(eq(PLAN_ID), eq(0L), eq(RESULT), eq(PROVIDER), any(Instant.class)))
                .thenAnswer(call -> saved(call.getArgument(4)));
        when(provider.matrix(LOCATIONS)).thenReturn(MATRIX);
        when(provider.directions(WAYPOINTS)).thenReturn(line);
        when(provider.routeLegs(WAYPOINTS)).thenReturn(ROAD_LEGS);
        var service = new ProviderPlanningService(plans, provider, true);

        var saved = service.optimize(PLAN_ID, 0).plan();
        when(plans.get(PLAN_ID)).thenReturn(saved);
        var first = service.dispatchRoutes(saved);

        assertEquals(List.of(70_000L, 110_001L), first.getFirst().legs().stream()
                .map(ProviderPlanningService.DispatchLeg::driveMillis).toList());
        assertEquals(List.of(600L, 601L), first.getFirst().legs().stream()
                .map(ProviderPlanningService.DispatchLeg::distanceMeters).toList());
        assertEquals(first, service.dispatchRoutes(saved));
        assertEquals(line, service.savedGeometry(PLAN_ID, 0, saved.optimization().calculatedAt())
                .getFirst().coordinates());
        verify(provider).matrix(LOCATIONS);
        verify(provider).routeLegs(WAYPOINTS);
        verify(provider).directions(WAYPOINTS);
    }

    @Test
    void reusesExactPlanAndOperationalCostsAndFetchesGeometryOnlyForSelectedEdges() {
        var plan = new SavedPlan(PLAN_ID, DEPOT_ID, CONTENT, 0, Instant.EPOCH, Instant.EPOCH, null);
        when(plans.get(PLAN_ID)).thenReturn(plan);
        when(plans.calculate(plan, MATRIX)).thenReturn(RESULT);
        when(plans.savePreparedOptimization(eq(PLAN_ID), eq(0L), eq(RESULT), eq(PROVIDER), any(Instant.class)))
                .thenAnswer(call -> saved(call.getArgument(4)));
        when(provider.matrix(LOCATIONS)).thenReturn(MATRIX);
        when(provider.directions(WAYPOINTS)).thenReturn(List.of(DEPOT, OUTBOUND_CORNER, STOP, RETURN_CORNER, DEPOT));
        when(provider.routeLegs(WAYPOINTS)).thenReturn(ROAD_LEGS);
        var service = new ProviderPlanningService(plans, provider, true);
        var saved = service.optimize(PLAN_ID, 0).plan();
        when(plans.get(PLAN_ID)).thenReturn(saved);
        var routing = service.prepareDispatchRoutes(saved).dynamicRouting();

        UUID positionId = new UUID(0, 27);
        GeoPoint actual = new GeoPoint(40.43, -79.979995);
        List<RoutingLocation> sources = List.of(new RoutingLocation(positionId, actual));
        Map<UUID, GeoPoint> destinations = Map.of(DEPOT_ID, DEPOT, STOP_ID, STOP);
        Map<UUID, GeoPoint> origins = Map.of(DEPOT_ID, DEPOT, STOP_ID, STOP, positionId, actual);
        var residual = cost(500, 31);
        var selected = cost(12_345, 42);
        var known = Map.of(DEPOT_ID, Map.of(STOP_ID, residual));
        when(provider.dispatchCosts(eq(sources), anyList())).thenAnswer(call -> {
            List<RoutingLocation> targets = call.getArgument(1);
            assertEquals(2, targets.size());
            return new TravelCost[][]{targets.stream().map(target -> target.id().equals(DEPOT_ID) ? selected : null)
                    .toArray(TravelCost[]::new)};
        });

        for (int attempt = 0; attempt < 2; attempt++) {
            var matrix = routing.costs(origins, destinations, known);
            assertEquals(residual, matrix.cost(DEPOT_ID, STOP_ID));
            assertEquals(MATRIX.cost(STOP_ID, DEPOT_ID), matrix.cost(STOP_ID, DEPOT_ID));
            assertEquals(selected, matrix.cost(positionId, DEPOT_ID));
            assertNull(matrix.costOrNull(positionId, STOP_ID));
        }
        verify(provider).dispatchCosts(eq(sources), anyList());
        verify(provider).routeLegs(anyList());

        var reused = routing.route(DEPOT, STOP_ID, residual);
        assertEquals(new ProviderPlanningService.DispatchLeg(STOP_ID, 500, 31, ROAD_LEGS.getFirst().coordinates()), reused);
        verify(provider).routeLegs(anyList());

        var snapped = new GeoPoint(40.43, -79.97999);
        var waypoints = List.of(actual, DEPOT);
        when(provider.routeLegs(waypoints)).thenReturn(List.of(new RoadLeg(cost(900, 700), List.of(snapped, DEPOT))));
        var leg = routing.route(actual, DEPOT_ID, selected);
        assertEquals(new ProviderPlanningService.DispatchLeg(DEPOT_ID, 12_345, 42, List.of(actual, snapped, DEPOT)), leg);
        verify(provider).routeLegs(waypoints);
    }

    @Test
    void doesNotQueryAlreadyKnownCostsAndRejectsMissingMatrixData() {
        var saved = saved(Instant.EPOCH);
        when(plans.get(PLAN_ID)).thenReturn(saved);
        when(provider.routeLegs(WAYPOINTS)).thenReturn(ROAD_LEGS);
        var routing = new ProviderPlanningService(plans, provider, false).prepareDispatchRoutes(saved).dynamicRouting();
        UUID positionId = new UUID(0, 29);
        GeoPoint actual = new GeoPoint(40.43, -79.979995);
        Map<UUID, GeoPoint> origins = Map.of(positionId, actual);
        Map<UUID, GeoPoint> destinations = Map.of(DEPOT_ID, DEPOT);
        TravelCost expected = cost(500, 31);
        assertEquals(expected, routing.costs(origins, destinations, Map.of(positionId, Map.of(DEPOT_ID, expected)))
                .cost(positionId, DEPOT_ID));
        verify(provider, never()).dispatchCosts(anyList(), anyList());

        when(provider.dispatchCosts(anyList(), anyList())).thenReturn(new TravelCost[1][0], new TravelCost[][]{{expected}});
        assertEquals(GeographyException.Kind.INVALID_RESPONSE,
                assertThrows(GeographyException.class, () -> routing.costs(origins, destinations, Map.of())).kind());
        assertEquals(expected, routing.costs(origins, destinations, Map.of()).cost(positionId, DEPOT_ID));
        verify(provider, times(2)).dispatchCosts(anyList(), anyList());
    }

    @Test
    void rejectsMissingOrDisconnectedGeometries() {
        var saved = saved(Instant.EPOCH);
        var disconnected = new RoadLeg(cost(60_000, 300), List.of(RETURN_CORNER, DEPOT));
        when(provider.routeLegs(WAYPOINTS)).thenReturn(List.of())
                .thenReturn(List.of(ROAD_LEGS.getFirst(), disconnected));
        var service = new ProviderPlanningService(plans, provider, false);

        for (int attempt = 0; attempt < 2; attempt++) {
            var error = assertThrows(GeographyException.class, () -> service.dispatchRoutes(saved));
            assertEquals(GeographyException.Kind.INVALID_RESPONSE, error.kind());
        }
    }

    @Test
    void rejectsAnEstimateReplacedDuringDirectionsRetrieval() {
        when(provider.routeLegs(WAYPOINTS)).thenReturn(ROAD_LEGS);
        when(plans.get(PLAN_ID)).thenReturn(saved(Instant.EPOCH.plusSeconds(1)));
        var service = new ProviderPlanningService(plans, provider, false);

        var failure = assertThrows(PlanFailure.class, () -> service.dispatchRoutes(saved(Instant.EPOCH)));

        assertEquals(PlanFailure.Kind.STALE_MATRIX, failure.kind());
    }

    @Test
    void reusesPreparedPairsAndUsesProviderCostsFromTheActualPositionForNewPairs() {
        var saved = saved(Instant.EPOCH);
        when(plans.get(PLAN_ID)).thenReturn(saved);
        when(provider.routeLegs(WAYPOINTS)).thenReturn(ROAD_LEGS);
        var service = new ProviderPlanningService(plans, provider, false);
        var prepared = service.prepareDispatchRoutes(saved);

        assertEquals(prepared.routes().getFirst().legs().getFirst(), prepared.routing().route(DEPOT, STOP_ID));
        assertEquals(prepared.routes().getFirst().legs().getLast(), prepared.routing().route(STOP, DEPOT_ID));
        verify(provider).routeLegs(anyList());

        var actual = new GeoPoint(40.43, -79.979995);
        var snapped = new GeoPoint(40.43, -79.97999);
        var returnPoints = List.of(actual, DEPOT);
        when(provider.routeLegs(returnPoints)).thenReturn(List.of(
                new RoadLeg(cost(12_345, 42), List.of(snapped, DEPOT))));
        var leg = prepared.routing().route(actual, DEPOT_ID);
        assertEquals(new ProviderPlanningService.DispatchLeg(DEPOT_ID, 12_345, 42,
                List.of(actual, snapped, DEPOT)), leg);
        verify(provider).routeLegs(returnPoints);
        verify(provider, never()).matrix(anyList());
    }

    @Test
    void rejectsAProviderRouteWithPositiveCostsAndNoMovementInItsGeometry() {
        var saved = saved(Instant.EPOCH);
        when(plans.get(PLAN_ID)).thenReturn(saved);
        when(provider.routeLegs(WAYPOINTS)).thenReturn(ROAD_LEGS);
        var service = new ProviderPlanningService(plans, provider, false);
        var prepared = service.prepareDispatchRoutes(saved);
        // Request a rounded origin at the depot so the repeated vertex passes waypoint matching.
        List<GeoPoint> nearby = List.of(new GeoPoint(40.43001, -79.98), DEPOT);
        when(provider.routeLegs(nearby)).thenReturn(List.of(new RoadLeg(cost(1_000, 100), List.of(DEPOT, DEPOT))));

        var failure = assertThrows(GeographyException.class,
                () -> prepared.routing().route(nearby.getFirst(), DEPOT_ID));
        assertEquals(GeographyException.Kind.INVALID_RESPONSE, failure.kind());
    }

    @Test
    void rejectsNewRoadGeometryThatDoesNotReachTheRequestedWaypoints() {
        var saved = saved(Instant.EPOCH);
        when(plans.get(PLAN_ID)).thenReturn(saved);
        when(provider.routeLegs(WAYPOINTS)).thenReturn(ROAD_LEGS);
        var service = new ProviderPlanningService(plans, provider, false);
        var prepared = service.prepareDispatchRoutes(saved);
        List<GeoPoint> requested = List.of(OUTBOUND_CORNER, DEPOT);
        when(provider.routeLegs(requested)).thenReturn(List.of(
                new RoadLeg(cost(5_000, 100), List.of(STOP, RETURN_CORNER))));

        var failure = assertThrows(GeographyException.class,
                () -> prepared.routing().route(OUTBOUND_CORNER, DEPOT_ID));
        assertEquals(GeographyException.Kind.INVALID_RESPONSE, failure.kind());
    }

    private static SavedPlan saved(Instant retrievedAt) {
        return new SavedPlan(PLAN_ID, DEPOT_ID, CONTENT, 0, Instant.EPOCH, Instant.EPOCH,
                new SavedPlan.Estimate(PROVIDER, retrievedAt, Instant.EPOCH, RESULT));
    }

    private static TravelCost cost(long milliseconds, long meters) {
        return new TravelCost(Duration.ofMillis(milliseconds), meters);
    }

    private static PlanAddress address(GeoPoint point, String name) {
        return new PlanAddress(name, point.latitude(), point.longitude(), PROVIDER, name);
    }
}
