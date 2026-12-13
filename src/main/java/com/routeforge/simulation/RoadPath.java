package com.routeforge.simulation;

import com.routeforge.provider.GeoPoint;

import java.util.Arrays;
import java.util.List;

/** Samples a road polyline by distance traveled, regardless of vertex spacing. */
final class RoadPath {
    private final List<GeoPoint> points;
    private final double[] cumulativeLengths;

    RoadPath(List<GeoPoint> points) {
        this.points = points;
        cumulativeLengths = new double[points.size()];
        for (int i = 1; i < points.size(); i++) {
            cumulativeLengths[i] = cumulativeLengths[i - 1] + angularDistance(points.get(i - 1), points.get(i));
        }
    }

    GeoPoint positionAt(double fraction) {
        if (fraction <= 0) {
            return points.getFirst();
        }
        double length = cumulativeLengths[cumulativeLengths.length - 1];
        if (fraction >= 1 || length == 0) {
            return points.getLast();
        }
        double distance = length * fraction;
        int match = Arrays.binarySearch(cumulativeLengths, distance);
        if (match >= 0) {
            return points.get(match);
        }
        int endIndex = -match - 1;
        int startIndex = endIndex - 1;
        GeoPoint start = points.get(startIndex);
        GeoPoint end = points.get(endIndex);
        double segmentFraction = (distance - cumulativeLengths[startIndex])
                / (cumulativeLengths[endIndex] - cumulativeLengths[startIndex]);
        double latitude = start.latitude() + segmentFraction * (end.latitude() - start.latitude());
        double longitude = start.longitude() + segmentFraction * longitudeDifference(start, end);
        return new GeoPoint(latitude, Math.IEEEremainder(longitude, 360));
    }

    private static double angularDistance(GeoPoint start, GeoPoint end) {
        double latitude = Math.toRadians(end.latitude() - start.latitude());
        double longitude = Math.toRadians(longitudeDifference(start, end));
        double sinLat = Math.sin(latitude / 2);
        double sinLon = Math.sin(longitude / 2);
        double haversine = sinLat * sinLat + Math.cos(Math.toRadians(start.latitude()))
                * Math.cos(Math.toRadians(end.latitude())) * sinLon * sinLon;
        return 2 * Math.asin(Math.sqrt(Math.min(1, haversine)));
    }

    private static double longitudeDifference(GeoPoint start, GeoPoint end) {
        return Math.IEEEremainder(end.longitude() - start.longitude(), 360);
    }
}
