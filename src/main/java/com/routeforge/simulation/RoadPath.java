package com.routeforge.simulation;

import com.routeforge.provider.GeoPoint;

import java.util.ArrayList;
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

    List<GeoPoint> traveled(double fraction) {
        if (fraction <= 0) return List.of();
        if (fraction >= 1) return points;
        double distance = cumulativeLengths[cumulativeLengths.length - 1] * fraction;
        List<GeoPoint> result = new ArrayList<>();
        for (int i = 0; i < points.size() && cumulativeLengths[i] < distance; i++) {
            result.add(points.get(i));
        }
        result.add(positionAt(fraction));
        return result.size() < 2 ? List.of() : List.copyOf(result);
    }

    List<GeoPoint> remaining(double fraction) {
        if (fraction <= 0) return points;
        if (fraction >= 1) return List.of();
        double distance = cumulativeLengths[cumulativeLengths.length - 1] * fraction;
        List<GeoPoint> result = new ArrayList<>();
        result.add(positionAt(fraction));
        for (int i = 1; i < points.size(); i++) {
            if (cumulativeLengths[i] > distance) result.add(points.get(i));
        }
        return result.size() < 2 ? List.of() : List.copyOf(result);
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
