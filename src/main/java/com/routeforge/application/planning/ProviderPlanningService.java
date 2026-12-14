package com.routeforge.application.planning;

import com.routeforge.domain.plan.PlanAddress;
import com.routeforge.domain.plan.PlanContent;
import com.routeforge.domain.routing.DriverRoute;
import com.routeforge.domain.routing.FleetRoutes;
import com.routeforge.domain.routing.TravelCost;
import com.routeforge.domain.routing.TravelMatrix;
import com.routeforge.provider.GeoPoint;
import com.routeforge.provider.GeographyException;
import com.routeforge.provider.GeographyProvider;
import com.routeforge.provider.GeographyProvider.RoadLeg;
import com.routeforge.provider.RoutingLocation;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigInteger;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/** Calls external services on immutable plan snapshots, outside database write transactions. */
@Service
public class ProviderPlanningService {
    // ORS allows up to 350 meters of waypoint snapping. Allow two more meters for coordinate rounding.
    private static final double DISPATCH_WAYPOINT_TOLERANCE_METERS = 352;
    private static final TravelCost SAME_POINT = new TravelCost(Duration.ZERO, 0);

    private final PlanService plans;
    private final GeographyProvider provider;
    private final boolean reuseProviderResponses;
    private final RecentValues<List<RoutingLocation>, MatrixSnapshot> matrices =
            new RecentValues<>(16, Duration.ofMinutes(10), Clock.systemUTC());
    private final RecentValues<List<GeoPoint>, List<GeoPoint>> roadShapes =
            new RecentValues<>(64, Duration.ofMinutes(10), Clock.systemUTC());
    private final RecentValues<List<GeoPoint>, List<RoadLeg>> roadLegs =
            new RecentValues<>(64, Duration.ofMinutes(10), Clock.systemUTC());

    public ProviderPlanningService(PlanService plans, GeographyProvider provider,
                                   @Value("${routeforge.geography.reuse-provider-responses:false}") boolean reuseProviderResponses) {
        this.plans = plans;
        this.provider = provider;
        this.reuseProviderResponses = reuseProviderResponses;
    }

    public GeographicEstimate optimize(UUID id, long routingRevision) {
        SavedPlan snapshot = current(id, routingRevision);
        List<RoutingLocation> locations = locations(snapshot);
        requireProvider();
        MatrixSnapshot matrix = matrix(locations);
        var result = plans.calculate(snapshot, matrix.costs());
        List<DriverGeometry> geometry = geometry(result.proposed(), locations);
        SavedPlan saved = plans.savePreparedOptimization(id, routingRevision, result, provider.name(), matrix.retrievedAt());
        return new GeographicEstimate(saved, geometry);
    }

    public List<DriverGeometry> savedGeometry(UUID id, long routingRevision, Instant calculatedAt) {
        SavedPlan snapshot = current(id, routingRevision);
        if (calculatedAt != null && (snapshot.optimization() == null
                || !calculatedAt.equals(snapshot.optimization().calculatedAt()))) {
            throw staleGeometry();
        }
        if (snapshot.optimization() == null) {
            throw new PlanFailure(PlanFailure.Kind.OPTIMIZATION_MISSING, "Optimize this plan before viewing its route lines.");
        }
        List<RoutingLocation> locations = locations(snapshot);
        requireProvider();
        List<DriverGeometry> geometry = geometry(snapshot.optimization().result().proposed(), locations);
        SavedPlan latest = current(id, routingRevision);
        if (!Objects.equals(snapshot.optimization(), latest.optimization())) {
            throw staleGeometry();
        }
        return geometry;
    }

    public String routingAttribution() {
        return provider.attribution();
    }

    /** Prepares route data once for the run and preserves the saved stop order and route totals. */
    public List<DispatchRoute> dispatchRoutes(SavedPlan snapshot) {
        return prepareDispatchRoutes(snapshot).routes();
    }

    public PreparedDispatchRoutes prepareDispatchRoutes(SavedPlan snapshot) {
        var estimate = snapshot.optimization();
        if (estimate == null) {
            throw new PlanFailure(PlanFailure.Kind.OPTIMIZATION_MISSING, "Optimize this plan before loading it in Dispatch.");
        }
        requireProvider();
        List<RoutingLocation> locations = locations(snapshot);
        Map<UUID, GeoPoint> points = pointsById(locations);
        MatrixSnapshot cached = reuseProviderResponses ? matrices.get(locations) : null;
        TravelMatrix original = cached != null && provider.name().equals(estimate.matrixSource())
                && cached.retrievedAt().equals(estimate.matrixRetrievedAt()) ? cached.costs() : null;
        List<DispatchRoute> routes = estimate.result().proposed().routes().stream()
                .map(route -> dispatchRoute(route, points, original)).toList();
        if (!estimate.equals(current(snapshot.id(), snapshot.routingRevision()).optimization())) {
            throw staleGeometry();
        }
        var dispatchRouting = new DispatchRoadRouting(snapshot.depotId(), points, routes, original);
        return new PreparedDispatchRoutes(routes, dispatchRouting, dispatchRouting);
    }

    private final class DispatchRoadRouting implements InterventionRouting, DynamicRouting {
        private final Map<UUID, GeoPoint> points;
        private final TravelMatrix original;
        private final Map<GeoPoint, UUID> waypointIds = new HashMap<>();
        private final Map<DirectedLeg, DispatchLeg> prepared = new HashMap<>();
        private final RecentValues<CoordinatePair, Optional<TravelCost>> operationalCosts =
                new RecentValues<>(2048, Duration.ofMinutes(10), Clock.systemUTC());

        private DispatchRoadRouting(UUID depotId, Map<UUID, GeoPoint> points,
                                    List<DispatchRoute> routes, TravelMatrix original) {
            this.points = Map.copyOf(points);
            this.original = original;
            points.forEach((id, point) -> registerWaypoint(waypointIds, point, id));
            for (DispatchRoute route : routes) {
                UUID originId = depotId;
                for (DispatchLeg leg : route.legs()) {
                    prepared.put(new DirectedLeg(originId, leg.destinationId()), leg);
                    registerWaypoint(waypointIds, leg.coordinates().getFirst(), originId);
                    registerWaypoint(waypointIds, leg.coordinates().getLast(), leg.destinationId());
                    originId = leg.destinationId();
                }
            }
        }

        @Override
        public DispatchLeg route(GeoPoint origin, UUID destinationId) {
            return route(origin, destinationId, null);
        }

        @Override
        public DispatchLeg route(GeoPoint origin, UUID destinationId, TravelCost selectedCost) {
            GeoPoint destination = Objects.requireNonNull(points.get(destinationId), "Unknown Dispatch destination");
            UUID originId = waypointIds.get(origin);
            DispatchLeg existing = prepared.get(new DirectedLeg(originId, destinationId));
            if (existing != null && (origin.equals(points.get(originId))
                    || origin.equals(existing.coordinates().getFirst()))) {
                long drive = selectedCost == null ? existing.driveMillis() : selectedCost.driveTime().toMillis();
                long distance = selectedCost == null ? existing.distanceMeters() : selectedCost.distanceMeters();
                return new DispatchLeg(destinationId, drive, distance,
                        anchorRoadStart(origin, existing.coordinates()));
            }
            if (SAME_POINT.equals(selectedCost) && origin.equals(destination)) {
                return new DispatchLeg(destinationId, 0, 0, List.of(origin, origin));
            }
            TravelCost matrixCost = selectedCost;
            if (matrixCost == null && original != null && originId != null) {
                matrixCost = original.cost(originId, destinationId);
            }
            return interventionLeg(origin, destinationId, destination, matrixCost);
        }

        @Override
        public TravelMatrix costs(Map<UUID, GeoPoint> origins, Map<UUID, GeoPoint> destinations,
                                  Map<UUID, Map<UUID, TravelCost>> known) {
            Map<UUID, GeoPoint> locations = new TreeMap<>(origins);
            destinations.forEach((id, point) -> {
                GeoPoint originPoint = locations.putIfAbsent(id, point);
                if (originPoint != null && !point.equals(originPoint)) {
                    throw new IllegalArgumentException("A routing location ID must identify the same position.");
                }
            });
            List<UUID> ids = List.copyOf(locations.keySet());
            Map<UUID, Integer> indexes = new HashMap<>();
            for (int index = 0; index < ids.size(); index++) indexes.put(ids.get(index), index);

            TravelCost[][] result = new TravelCost[ids.size()][ids.size()];
            Map<UUID, GeoPoint> missingOrigins = new TreeMap<>();
            Map<UUID, GeoPoint> missingDestinations = new TreeMap<>();
            List<DirectedLeg> missing = new ArrayList<>();
            origins.forEach((originId, origin) -> {
                Map<UUID, TravelCost> row = known.getOrDefault(originId, Map.of());
                destinations.forEach((destinationId, destination) -> {
                    TravelCost suppliedCost = row.get(destinationId);
                    Optional<TravelCost> cost = suppliedCost == null ? cachedCost(origin, destination) : Optional.of(suppliedCost);
                    if (cost == null) {
                        missing.add(new DirectedLeg(originId, destinationId));
                        missingOrigins.put(originId, origin);
                        missingDestinations.put(destinationId, destination);
                    } else {
                        result[indexes.get(originId)][indexes.get(destinationId)] = cost.orElse(null);
                    }
                });
            });
            if (!missing.isEmpty()) {
                var fetched = loadCosts(missingOrigins, missingDestinations);
                for (DirectedLeg pair : missing) {
                    GeoPoint origin = origins.get(pair.originId());
                    GeoPoint destination = destinations.get(pair.destinationId());
                    CoordinatePair key = new CoordinatePair(origin, destination);
                    Optional<TravelCost> cost = fetched.get(key);
                    result[indexes.get(pair.originId())][indexes.get(pair.destinationId())] = cost.orElse(null);
                    if (reuseProviderResponses) operationalCosts.put(key, cost);
                }
            }
            return TravelMatrix.withUnreachableEdges(ids, result);
        }

        private Optional<TravelCost> cachedCost(GeoPoint origin, GeoPoint destination) {
            if (origin.equals(destination)) return Optional.of(SAME_POINT);
            UUID originId = waypointIds.get(origin);
            UUID destinationId = waypointIds.get(destination);
            if (original != null && originId != null && destinationId != null
                    && origin.equals(points.get(originId)) && destination.equals(points.get(destinationId))) {
                return Optional.of(original.cost(originId, destinationId));
            }
            return reuseProviderResponses ? operationalCosts.get(new CoordinatePair(origin, destination)) : null;
        }
    }

    private Map<CoordinatePair, Optional<TravelCost>> loadCosts(Map<UUID, GeoPoint> missingOrigins,
                                                                Map<UUID, GeoPoint> missingDestinations) {
        requireProvider();
        List<RoutingLocation> origins = routingLocations(missingOrigins);
        List<RoutingLocation> destinations = routingLocations(missingDestinations);
        TravelCost[][] costs = provider.dispatchCosts(origins, destinations);
        if (costs == null || costs.length != origins.size()) throw invalidDispatchMatrix();
        Map<CoordinatePair, Optional<TravelCost>> result = new HashMap<>();
        for (int origin = 0; origin < origins.size(); origin++) {
            TravelCost[] row = costs[origin];
            if (row == null || row.length != destinations.size()) throw invalidDispatchMatrix();
            for (int destination = 0; destination < destinations.size(); destination++) {
                result.put(new CoordinatePair(origins.get(origin).point(), destinations.get(destination).point()),
                        Optional.ofNullable(row[destination]));
            }
        }
        return result;
    }

    private static List<RoutingLocation> routingLocations(Map<UUID, GeoPoint> points) {
        Map<GeoPoint, RoutingLocation> locations = new LinkedHashMap<>();
        points.forEach((id, point) -> locations.computeIfAbsent(point, key -> new RoutingLocation(id, key)));
        return List.copyOf(locations.values());
    }

    private static GeographyException invalidDispatchMatrix() {
        return new GeographyException(GeographyException.Kind.INVALID_RESPONSE,
                "The routing service did not return every requested road estimate.");
    }

    private static void registerWaypoint(Map<GeoPoint, UUID> waypointIds, GeoPoint point, UUID id) {
        if (!waypointIds.containsKey(point)) {
            waypointIds.put(point, id);
        } else if (!id.equals(waypointIds.get(point))) {
            // Multiple stops can snap to the same point. Use directions costs if its identity is ambiguous.
            waypointIds.put(point, null);
        }
    }

    private DispatchLeg interventionLeg(GeoPoint origin, UUID destinationId, GeoPoint destination, TravelCost matrixCost) {
        try {
            requireProvider();
            RoadLeg road = roadLegs(List.of(origin, destination)).getFirst();
            TravelCost cost = matrixCost == null ? road.cost() : matrixCost;
            if (origin.straightLineDistanceMeters(road.coordinates().getFirst()) > DISPATCH_WAYPOINT_TOLERANCE_METERS
                    || destination.straightLineDistanceMeters(road.coordinates().getLast())
                    > DISPATCH_WAYPOINT_TOLERANCE_METERS) {
                throw new GeographyException(GeographyException.Kind.INVALID_RESPONSE,
                        "The routing service returned a road line too far from a requested waypoint.");
            }
            if ((cost.distanceMeters() > 0 || !cost.driveTime().isZero())
                    && road.coordinates().stream().allMatch(road.coordinates().getFirst()::equals)) {
                throw invalidRoadLegs();
            }
            return new DispatchLeg(destinationId, cost.driveTime().toMillis(), cost.distanceMeters(),
                    anchorRoadStart(origin, road.coordinates()));
        } catch (GeographyException error) {
            throw new GeographyException(error.kind(), "The preview could not prepare a road route. "
                    + error.getMessage());
        } catch (ArithmeticException error) {
            throw new GeographyException(GeographyException.Kind.INVALID_RESPONSE,
                    "The preview received a road travel estimate that is too large to simulate.");
        }
    }

    private static List<GeoPoint> anchorRoadStart(GeoPoint origin, List<GeoPoint> coordinates) {
        if (origin.equals(coordinates.getFirst())) {
            return coordinates;
        }
        // Keep the current marker position when directions round or snap the routing waypoint.
        List<GeoPoint> anchored = new ArrayList<>(coordinates.size() + 1);
        anchored.add(origin);
        anchored.addAll(coordinates);
        return List.copyOf(anchored);
    }

    private DispatchRoute dispatchRoute(DriverRoute route, Map<UUID, GeoPoint> points, TravelMatrix original) {
        if (route.stopIds().isEmpty()) {
            return new DispatchRoute(route.driverId(), List.of());
        }
        List<UUID> ids = waypointIds(route);
        List<RoadLeg> roads = roadLegs(ids.stream().map(points::get).toList());
        List<TravelCost> exactCosts = matrixLegCosts(ids, route.driving(), original);
        List<Long> milliseconds;
        List<Long> meters;
        if (exactCosts.isEmpty()) {
            List<Long> times = roads.stream().map(leg -> leg.cost().driveTime().toMillis()).toList();
            List<Long> distances = roads.stream().map(leg -> leg.cost().distanceMeters()).toList();
            milliseconds = apportion(route.driving().driveTime().toMillis(), times, distances);
            meters = apportion(route.driving().distanceMeters(), distances, times);
        } else {
            milliseconds = exactCosts.stream().map(cost -> cost.driveTime().toMillis()).toList();
            meters = exactCosts.stream().map(TravelCost::distanceMeters).toList();
        }
        List<DispatchLeg> legs = new ArrayList<>(roads.size());
        for (int index = 0; index < roads.size(); index++) {
            legs.add(new DispatchLeg(ids.get(index + 1), milliseconds.get(index), meters.get(index),
                    roads.get(index).coordinates()));
        }
        return new DispatchRoute(route.driverId(), List.copyOf(legs));
    }

    private static List<TravelCost> matrixLegCosts(List<UUID> ids, TravelCost total, TravelMatrix original) {
        if (original == null) {
            return List.of();
        }
        var costs = new ArrayList<TravelCost>(ids.size() - 1);
        Duration time = Duration.ZERO;
        long distance = 0;
        for (int index = 1; index < ids.size(); index++) {
            TravelCost cost = original.cost(ids.get(index - 1), ids.get(index));
            costs.add(cost);
            time = time.plus(cost.driveTime());
            distance = Math.addExact(distance, cost.distanceMeters());
        }
        return time.equals(total.driveTime()) && distance == total.distanceMeters() ? costs : List.of();
    }

    /** Directions supply the proportions once the original matrix is no longer available. */
    private static List<Long> apportion(long total, List<Long> weights, List<Long> alternateWeights) {
        if (total == 0) {
            return Collections.nCopies(weights.size(), 0L);
        }
        if (weights.stream().allMatch(weight -> weight == 0)) {
            weights = alternateWeights;
        }
        BigInteger weightTotal = weights.stream().map(BigInteger::valueOf).reduce(BigInteger.ZERO, BigInteger::add);
        if (weightTotal.signum() == 0) {
            throw invalidRoadLegs();
        }

        // Allocate at cumulative boundaries so every leg is nonnegative and their sum is exact.
        var shares = new ArrayList<Long>(weights.size());
        BigInteger scaledTotal = BigInteger.valueOf(total);
        BigInteger cursor = BigInteger.ZERO;
        long assigned = 0;
        for (long weight : weights) {
            cursor = cursor.add(BigInteger.valueOf(weight));
            long boundary = scaledTotal.multiply(cursor).divide(weightTotal).longValueExact();
            shares.add(boundary - assigned);
            assigned = boundary;
        }
        return shares;
    }

    private List<RoadLeg> roadLegs(List<GeoPoint> waypoints) {
        List<RoadLeg> cached = reuseProviderResponses ? roadLegs.get(waypoints) : null;
        if (cached != null) {
            return cached;
        }
        List<RoadLeg> legs = provider.routeLegs(waypoints);
        if (legs == null || legs.size() != waypoints.size() - 1) {
            throw invalidRoadLegs();
        }
        List<GeoPoint> line = new ArrayList<>();
        for (RoadLeg leg : legs) {
            if (leg == null || leg.coordinates().size() < 2) {
                throw invalidRoadLegs();
            }
            if (line.isEmpty()) {
                line.addAll(leg.coordinates());
            } else {
                if (!line.getLast().equals(leg.coordinates().getFirst())) {
                    throw invalidRoadLegs();
                }
                line.addAll(leg.coordinates().subList(1, leg.coordinates().size()));
            }
        }
        List<RoadLeg> snapshot = List.copyOf(legs);
        if (reuseProviderResponses) {
            roadLegs.put(waypoints, snapshot);
            roadShapes.put(waypoints, List.copyOf(line));
        }
        return snapshot;
    }

    private static GeographyException invalidRoadLegs() {
        return new GeographyException(GeographyException.Kind.INVALID_RESPONSE,
                "The routing service did not return a usable road route for every delivery leg. Reload the plan to retry.");
    }

    private SavedPlan current(UUID id, long routingRevision) {
        SavedPlan plan = plans.get(id);
        PlanService.checkRoutingRevision(plan, routingRevision);
        return plan;
    }

    private static PlanFailure staleGeometry() {
        return new PlanFailure(PlanFailure.Kind.STALE_MATRIX, "The saved route result changed. Reload the plan.");
    }

    private List<RoutingLocation> locations(SavedPlan plan) {
        List<RoutingLocation> locations = new ArrayList<>();
        locations.add(new RoutingLocation(plan.depotId(), point(plan.content().depot(), "the depot")));
        List<PlanContent.Stop> stops = plan.content().stops();
        for (int i = 0; i < stops.size(); i++) {
            PlanContent.Stop stop = stops.get(i);
            locations.add(new RoutingLocation(stop.id(), point(stop.location(), "stop " + (i + 1))));
        }
        return List.copyOf(locations);
    }

    private GeoPoint point(PlanAddress address, String role) {
        if (address.latitude() == null || address.longitude() == null
                || !provider.name().equalsIgnoreCase(address.provider())) {
            throw new IllegalArgumentException("Look up and confirm " + role + " before calculating road routes.");
        }
        return new GeoPoint(address.latitude(), address.longitude());
    }

    private MatrixSnapshot matrix(List<RoutingLocation> locations) {
        MatrixSnapshot cached = reuseProviderResponses ? matrices.get(locations) : null;
        if (cached != null) {
            return cached;
        }
        var snapshot = new MatrixSnapshot(provider.matrix(locations), Instant.now().truncatedTo(ChronoUnit.MILLIS));
        if (reuseProviderResponses) {
            matrices.put(locations, snapshot);
        }
        return snapshot;
    }

    private List<DriverGeometry> geometry(FleetRoutes fleet, List<RoutingLocation> locations) {
        Map<UUID, GeoPoint> points = pointsById(locations);
        return fleet.routes().stream().filter(route -> !route.stopIds().isEmpty())
                .map(route -> new DriverGeometry(route.driverId(),
                        roadShape(waypointIds(route).stream().map(points::get).toList())))
                .toList();
    }

    private static Map<UUID, GeoPoint> pointsById(List<RoutingLocation> locations) {
        Map<UUID, GeoPoint> points = new HashMap<>();
        for (RoutingLocation location : locations) {
            points.put(location.id(), location.point());
        }
        return points;
    }

    private static List<UUID> waypointIds(DriverRoute route) {
        List<UUID> ids = new ArrayList<>();
        ids.add(route.startLocationId());
        ids.addAll(route.stopIds());
        ids.add(route.depotId());
        return ids;
    }

    private List<GeoPoint> roadShape(List<GeoPoint> waypoints) {
        List<GeoPoint> cached = reuseProviderResponses ? roadShapes.get(waypoints) : null;
        if (cached != null) {
            return cached;
        }
        List<GeoPoint> coordinates = List.copyOf(provider.directions(waypoints));
        if (coordinates.size() < 2) {
            throw new GeographyException(GeographyException.Kind.INVALID_RESPONSE,
                    "The routing service did not return a drawable road route. Retry optimization.");
        }
        if (reuseProviderResponses) {
            roadShapes.put(waypoints, coordinates);
        }
        return coordinates;
    }

    private void requireProvider() {
        if (!provider.configured()) {
            throw missingCredentials();
        }
    }

    static GeographyException missingCredentials() {
        return new GeographyException(GeographyException.Kind.NOT_CONFIGURED,
                "The routing service is not configured. Set the server's routing API key and restart RouteForge.");
    }

    public record GeographicEstimate(SavedPlan plan, List<DriverGeometry> geometry) {}

    public record DriverGeometry(UUID driverId, List<GeoPoint> coordinates) {}

    public record DispatchRoute(UUID driverId, List<DispatchLeg> legs) {}

    public record DispatchLeg(UUID destinationId, long driveMillis, long distanceMeters, List<GeoPoint> coordinates) {}

    public record PreparedDispatchRoutes(List<DispatchRoute> routes, InterventionRouting routing,
                                         DynamicRouting dynamicRouting) {}

    @FunctionalInterface
    public interface InterventionRouting {
        DispatchLeg route(GeoPoint origin, UUID destinationId);
    }

    public interface DynamicRouting {
        TravelMatrix costs(Map<UUID, GeoPoint> origins, Map<UUID, GeoPoint> destinations,
                           Map<UUID, Map<UUID, TravelCost>> known);

        DispatchLeg route(GeoPoint origin, UUID destinationId, TravelCost selectedCost);
    }

    private record DirectedLeg(UUID originId, UUID destinationId) {}

    private record CoordinatePair(GeoPoint origin, GeoPoint destination) {}

    private record MatrixSnapshot(TravelMatrix costs, Instant retrievedAt) {}
}
