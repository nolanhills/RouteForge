package com.routeforge.provider;

/** Geographic coordinates in named fields so consumers do not have to infer axis order. */
public record GeoPoint(double latitude, double longitude) {
    private static final double EARTH_RADIUS_METERS = 6_371_008.8;

    public GeoPoint {
        if (!Double.isFinite(latitude) || Math.abs(latitude) > 90
                || !Double.isFinite(longitude) || Math.abs(longitude) > 180) {
            throw new IllegalArgumentException("A geographic point needs valid latitude and longitude.");
        }
    }

    public double straightLineDistanceMeters(GeoPoint point) {
        double centerLatitude = Math.toRadians(latitude);
        double pointLatitude = Math.toRadians(point.latitude());
        double halfLatitude = Math.sin((pointLatitude - centerLatitude) / 2);
        double halfLongitude = Math.sin(Math.toRadians(point.longitude() - longitude) / 2);
        double haversine = halfLatitude * halfLatitude
                + Math.cos(centerLatitude) * Math.cos(pointLatitude) * halfLongitude * halfLongitude;
        return 2 * EARTH_RADIUS_METERS * Math.asin(Math.sqrt(Math.min(1, haversine)));
    }
}
