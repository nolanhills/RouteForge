package com.routeforge.optimization;

import com.routeforge.domain.routing.TravelMatrix;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Sequences a driver's assigned stops by outgoing drive time, breaking ties in input order. */
final class NearestNeighbor {
    List<UUID> sequence(UUID start, List<UUID> assignedStops, TravelMatrix matrix) {
        List<UUID> remaining = new ArrayList<>(assignedStops);
        List<UUID> ordered = new ArrayList<>(remaining.size());
        UUID current = start;
        while (!remaining.isEmpty()) {
            int nearest = 0;
            Duration shortest = matrix.cost(current, remaining.getFirst()).driveTime();
            for (int i = 1; i < remaining.size(); i++) {
                Duration candidate = matrix.cost(current, remaining.get(i)).driveTime();
                if (candidate.compareTo(shortest) < 0) {
                    nearest = i;
                    shortest = candidate;
                }
            }
            current = remaining.remove(nearest);
            ordered.add(current);
        }
        return List.copyOf(ordered);
    }
}
