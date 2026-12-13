package com.routeforge.provider;

import java.util.Objects;

/** A confirmed depot and an optional straight-line radius around it. */
public record SearchArea(GeoPoint center, Integer radiusMiles) {
    private static final double EARTH_RADIUS_METERS = 6_371_008.8;
    private static final long MILLIMETERS_PER_MILE = 1_609_344;

    public SearchArea {
        Objects.requireNonNull(center, "Search center is required");
        if (radiusMiles != null && radiusMiles != 5 && radiusMiles != 10 && radiusMiles != 25 && radiusMiles != 50) {
            throw new IllegalArgumentException("Search radius must be 5, 10, 25, or 50 miles");
        }
    }

    public double radiusKilometers() {
        return radiusMiles * MILLIMETERS_PER_MILE / 1_000_000.0;
    }

    public double straightLineDistanceMeters(GeoPoint point) {
        double centerLatitude = Math.toRadians(center.latitude());
        double pointLatitude = Math.toRadians(point.latitude());
        double halfLatitude = Math.sin((pointLatitude - centerLatitude) / 2);
        double halfLongitude = Math.sin(Math.toRadians(point.longitude() - center.longitude()) / 2);
        double haversine = halfLatitude * halfLatitude
                + Math.cos(centerLatitude) * Math.cos(pointLatitude) * halfLongitude * halfLongitude;
        return 2 * EARTH_RADIUS_METERS * Math.asin(Math.sqrt(Math.min(1, haversine)));
    }
}
