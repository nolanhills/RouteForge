package com.routeforge.provider;

/** Geographic coordinates in named fields so consumers do not have to infer axis order. */
public record GeoPoint(double latitude, double longitude) {
    public GeoPoint {
        if (!Double.isFinite(latitude) || Math.abs(latitude) > 90
                || !Double.isFinite(longitude) || Math.abs(longitude) > 180) {
            throw new IllegalArgumentException("A geographic point needs valid latitude and longitude.");
        }
    }
}
