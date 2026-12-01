package com.routeforge.domain.routing;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;

/** The location and time from which a driver can take new work. */
public record DriverAvailability(UUID driverId, UUID startLocationId, Duration availableAt, boolean available) {
    public DriverAvailability {
        Objects.requireNonNull(driverId, "Driver ID is required");
        Objects.requireNonNull(startLocationId, "Starting location is required");
        Objects.requireNonNull(availableAt, "Availability time is required");
        if (availableAt.isNegative()) {
            throw new IllegalArgumentException("Availability time must be nonnegative");
        }
    }

    public static DriverAvailability atDepot(UUID driverId, UUID depotId) {
        return new DriverAvailability(driverId, depotId, Duration.ZERO, true);
    }
}
