package com.routeforge.domain.routing;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** An evaluated route that starts and ends at the shared depot. */
public record DriverRoute(
        UUID driverId, UUID depotId, List<UUID> stopIds, TravelCost driving, Duration serviceTime) {
    public DriverRoute {
        Objects.requireNonNull(driverId, "Driver ID is required");
        Objects.requireNonNull(depotId, "Depot ID is required");
        stopIds = List.copyOf(stopIds);
        Objects.requireNonNull(driving, "Driving metrics are required");
        Objects.requireNonNull(serviceTime, "Service time is required");
        if (serviceTime.isNegative()) {
            throw new IllegalArgumentException("Service time must be nonnegative");
        }
    }

    /** Estimated time from departure until the driver's return to the depot. */
    public Duration estimatedFinishTime() {
        return driving.driveTime().plus(serviceTime);
    }
}
