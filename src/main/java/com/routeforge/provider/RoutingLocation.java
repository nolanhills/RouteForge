package com.routeforge.provider;

import java.util.Objects;
import java.util.UUID;

public record RoutingLocation(UUID id, GeoPoint point) {
    public RoutingLocation {
        Objects.requireNonNull(id, "Location ID is required");
        Objects.requireNonNull(point, "Location coordinates are required");
    }
}
