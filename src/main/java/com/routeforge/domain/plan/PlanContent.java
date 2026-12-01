package com.routeforge.domain.plan;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Editable Planner fields. The list order is the dispatcher’s saved input order. */
public record PlanContent(String name, PlanAddress depot, List<Driver> drivers, List<Stop> stops) {
    public static final int MAX_DRIVERS = 4;
    public static final int MAX_STOPS = 20;

    public PlanContent {
        name = PlanAddress.requiredText(name, "Plan name", 120);
        Objects.requireNonNull(depot, "Depot is required");
        drivers = List.copyOf(drivers);
        stops = List.copyOf(stops);
        if (drivers.isEmpty() || drivers.size() > MAX_DRIVERS || stops.isEmpty() || stops.size() > MAX_STOPS) {
            throw new IllegalArgumentException("A saved plan needs 1 to 4 drivers and 1 to 20 delivery stops");
        }
        rejectRepeatedIds(drivers.stream().map(Driver::id).toList(), "Driver");
        rejectRepeatedIds(stops.stream().map(Stop::id).toList(), "Stop");
        Set<String> addresses = new HashSet<>();
        Set<ProviderLocation> providerLocations = new HashSet<>();
        for (Stop stop : stops) {
            PlanAddress location = stop.location();
            if (!addresses.add(location.normalizedAddress()) || (location.provider() != null &&
                    !providerLocations.add(new ProviderLocation(location.provider().toLowerCase(Locale.ROOT),
                            location.providerLocationId())))) {
                throw new IllegalArgumentException("Duplicate delivery destination: " + location.address());
            }
        }
    }

    private static void rejectRepeatedIds(List<UUID> ids, String type) {
        Set<UUID> seen = new HashSet<>();
        for (UUID id : ids) {
            if (id != null && !seen.add(id)) {
                throw new IllegalArgumentException(type + " IDs must be unique within the plan");
            }
        }
    }

    public boolean hasSameRoutingInputs(PlanContent other) {
        return depot.equals(other.depot)
                && drivers.stream().map(Driver::id).toList().equals(other.drivers.stream().map(Driver::id).toList())
                && stops.stream().map(stop -> new RoutingStop(stop.id(), stop.location())).toList()
                .equals(other.stops.stream().map(stop -> new RoutingStop(stop.id(), stop.location())).toList());
    }

    public record Driver(UUID id, String name) {
        public Driver {
            name = PlanAddress.requiredText(name, "Driver name", 120);
        }
    }

    public record Stop(UUID id, PlanAddress location, String label) {
        public Stop {
            Objects.requireNonNull(location, "Stop location is required");
            label = PlanAddress.optionalText(label, "Stop label", 120);
        }
    }

    private record ProviderLocation(String provider, String id) {}

    private record RoutingStop(UUID id, PlanAddress location) {}
}
