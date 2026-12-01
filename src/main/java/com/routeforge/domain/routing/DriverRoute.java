package com.routeforge.domain.routing;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** An evaluated route from the driver's starting location back to the shared depot. */
public record DriverRoute(
        UUID driverId, UUID depotId, List<UUID> stopIds, TravelCost driving, Duration serviceTime,
        UUID startLocationId, Duration availableAt) {
    public DriverRoute(UUID driverId, UUID depotId, List<UUID> stopIds, TravelCost driving, Duration serviceTime) {
        this(driverId, depotId, stopIds, driving, serviceTime, depotId, Duration.ZERO);
    }

    public DriverRoute {
        Objects.requireNonNull(driverId, "Driver ID is required");
        Objects.requireNonNull(depotId, "Depot ID is required");
        stopIds = List.copyOf(stopIds);
        Objects.requireNonNull(driving, "Driving metrics are required");
        Objects.requireNonNull(serviceTime, "Service time is required");
        Objects.requireNonNull(startLocationId, "Starting location is required");
        Objects.requireNonNull(availableAt, "Availability time is required");
        if (serviceTime.isNegative()) {
            throw new IllegalArgumentException("Service time must be nonnegative");
        }
        if (availableAt.isNegative()) {
            throw new IllegalArgumentException("Availability time must be nonnegative");
        }
    }

    /** Estimated finish measured from the same time origin as the driver's availability. */
    public Duration estimatedFinishTime() {
        return availableAt.plus(driving.driveTime()).plus(serviceTime);
    }
}
