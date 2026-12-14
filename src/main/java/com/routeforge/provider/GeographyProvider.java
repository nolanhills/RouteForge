package com.routeforge.provider;

import com.routeforge.domain.plan.PlanAddress;
import com.routeforge.domain.routing.TravelCost;
import com.routeforge.domain.routing.TravelMatrix;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Geographic data for planning and dispatch. Driver assignment and stop ordering stay in RouteForge. */
public interface GeographyProvider {
    boolean configured();

    String name();

    default String attribution() {
        return "Geocoding and routing by " + name();
    }

    List<PlanAddress> search(String query);

    /** Search for routable destinations, with an optional area around the depot. */
    default List<PlaceMatch> search(String query, SearchArea area) {
        return search(query).stream().map(location -> new PlaceMatch(location, null, null)).toList();
    }

    TravelMatrix matrix(List<RoutingLocation> locations);

    /** Directed road costs in the requested origin and destination order. Null cells are unreachable. */
    default TravelCost[][] dispatchCosts(List<RoutingLocation> origins, List<RoutingLocation> destinations) {
        var locations = new LinkedHashMap<UUID, RoutingLocation>();
        for (var origin : origins) locations.put(origin.id(), origin);
        for (var destination : destinations) locations.putIfAbsent(destination.id(), destination);
        TravelMatrix matrix = matrix(List.copyOf(locations.values()));
        TravelCost[][] costs = new TravelCost[origins.size()][destinations.size()];
        for (int origin = 0; origin < origins.size(); origin++) {
            for (int destination = 0; destination < destinations.size(); destination++) {
                costs[origin][destination] = matrix.costOrNull(origins.get(origin).id(), destinations.get(destination).id());
            }
        }
        return costs;
    }

    List<GeoPoint> directions(List<GeoPoint> waypoints);

    /** A driving line and estimate for each consecutive pair of waypoints, in request order. */
    default List<RoadLeg> routeLegs(List<GeoPoint> waypoints) {
        throw new GeographyException(GeographyException.Kind.SERVICE_UNAVAILABLE,
                "The configured routing provider does not supply road legs for Dispatch.");
    }

    record RoadLeg(TravelCost cost, List<GeoPoint> coordinates) {
        public RoadLeg {
            Objects.requireNonNull(cost, "Road leg cost is required");
            coordinates = List.copyOf(coordinates);
        }
    }

    record PlaceMatch(PlanAddress location, String name, String details, String kind, String quality) {
        public PlaceMatch(PlanAddress location, String name, String details) {
            this(location, name, details, null, null);
        }
    }
}
