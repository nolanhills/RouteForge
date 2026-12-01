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

    TravelMatrix matrix(List<RoutingLocation> locations);

    List<GeoPoint> directions(List<GeoPoint> waypoints);
}
