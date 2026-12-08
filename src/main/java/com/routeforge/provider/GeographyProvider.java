package com.routeforge.provider;

import com.routeforge.domain.plan.PlanAddress;
import com.routeforge.domain.routing.TravelMatrix;

import java.util.List;

/** Geographic data for the planner. Driver assignment and stop ordering stay in RouteForge. */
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

    List<GeoPoint> directions(List<GeoPoint> waypoints);

    record PlaceMatch(PlanAddress location, String name, String details, String kind, String quality) {
        public PlaceMatch(PlanAddress location, String name, String details) {
            this(location, name, details, null, null);
        }
    }
}
