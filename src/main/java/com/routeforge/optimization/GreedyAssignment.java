package com.routeforge.optimization;

import com.routeforge.domain.routing.DeliveryService;
import com.routeforge.domain.routing.DriverAvailability;
import com.routeforge.domain.routing.TravelMatrix;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Assigns the longest depot round trips first using provisional route completion times. */
final class GreedyAssignment {
    List<List<UUID>> assign(RoutingProblem problem, boolean requireNonemptyRoutes) {
        UUID depot = problem.depotId();
        TravelMatrix matrix = problem.matrix();
        List<RankedStop> rankedStops = problem.stops().stream()
                .map(stop -> new RankedStop(stop, matrix.cost(depot, stop).driveTime()
                        .plus(matrix.cost(stop, depot).driveTime())))
                .sorted(Comparator.comparing(RankedStop::roundTrip).reversed())
                .toList();
        List<DraftRoute> routes = problem.drivers().stream().map(DraftRoute::new).toList();
        Map<UUID, DraftRoute> assignments = new HashMap<>();
        int idleDrivers = routes.size();
        boolean reserveStops = requireNonemptyRoutes && rankedStops.size() >= idleDrivers;

        for (int i = 0; i < rankedStops.size(); i++) {
            UUID stop = rankedStops.get(i).id();
            Duration returnTime = matrix.cost(stop, depot).driveTime();
            boolean mustUseIdleDriver = reserveStops && rankedStops.size() - i == idleDrivers;
            DraftRoute selected = null;
            Duration selectedServiceEnd = null;
            Duration earliestFinish = null;
            for (DraftRoute route : routes) {
                if (mustUseIdleDriver && route.hasAssignment) {
                    continue;
                }
                Duration serviceEnd = route.timeAtTail.plus(matrix.cost(route.tail, stop).driveTime())
                        .plus(DeliveryService.DURATION);
                Duration finish = serviceEnd.plus(returnTime);
                if (earliestFinish == null || finish.compareTo(earliestFinish) < 0) {
                    selected = route;
                    selectedServiceEnd = serviceEnd;
                    earliestFinish = finish;
                }
            }

            if (!selected.hasAssignment) {
                idleDrivers--;
            }
            selected.hasAssignment = true;
            selected.tail = stop;
            selected.timeAtTail = selectedServiceEnd;
            assignments.put(stop, selected);
        }

        // Nearest Neighbor breaks time ties in saved stop order, even though assignment visits a ranked list.
        for (UUID stop : problem.stops()) {
            assignments.get(stop).stops.add(stop);
        }
        return routes.stream().map(route -> List.copyOf(route.stops)).toList();
    }

    private record RankedStop(UUID id, Duration roundTrip) {}

    private static final class DraftRoute {
        private final List<UUID> stops = new ArrayList<>();
        private UUID tail;
        private Duration timeAtTail;
        private boolean hasAssignment;

        private DraftRoute(DriverAvailability driver) {
            tail = driver.startLocationId();
            timeAtTail = driver.availableAt();
        }
    }
}
