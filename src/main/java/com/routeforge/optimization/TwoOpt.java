package com.routeforge.optimization;

import com.routeforge.domain.routing.TravelMatrix;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Improves a fixed assignment by reversing stop segments using full directed route times. */
final class TwoOpt {
    List<UUID> improve(UUID start, UUID depot, List<UUID> orderedStops, TravelMatrix matrix) {
        if (orderedStops.size() < 2) {
            return List.copyOf(orderedStops);
        }

        List<UUID> stops = new ArrayList<>(orderedStops);
        Duration incumbentTime = driveTime(start, depot, stops, matrix, 0, 0);
        while (true) {
            Duration bestTime = incumbentTime;
            int bestFirst = -1;
            int bestLast = -1;
            for (int first = 0; first < stops.size() - 1; first++) {
                for (int last = first + 1; last < stops.size(); last++) {
                    Duration candidateTime = driveTime(start, depot, stops, matrix, first, last);
                    if (candidateTime.compareTo(bestTime) < 0) {
                        bestTime = candidateTime;
                        bestFirst = first;
                        bestLast = last;
                    }
                }
            }

            if (bestFirst == -1) {
                return List.copyOf(stops);
            }
            Collections.reverse(stops.subList(bestFirst, bestLast + 1));
            incumbentTime = bestTime;
        }
    }

    private Duration driveTime(UUID start, UUID depot, List<UUID> stops, TravelMatrix matrix, int first, int last) {
        Duration time = Duration.ZERO;
        UUID previous = start;
        for (int i = 0; i < stops.size(); i++) {
            // Read the proposed reversal backwards without copying or mutating the incumbent order.
            int stopIndex = i >= first && i <= last ? last - (i - first) : i;
            UUID stop = stops.get(stopIndex);
            time = time.plus(matrix.cost(previous, stop).driveTime());
            previous = stop;
        }
        return time.plus(matrix.cost(previous, depot).driveTime());
    }
}
