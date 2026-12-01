package com.routeforge.domain.routing;

import java.time.Duration;
import java.util.Objects;

/** The road estimate for one directed leg. */
public record TravelCost(Duration driveTime, long distanceMeters) {
    public TravelCost {
        Objects.requireNonNull(driveTime, "Drive time is required");
        if (driveTime.isNegative() || distanceMeters < 0) {
            throw new IllegalArgumentException("Drive time and distance must be nonnegative");
        }
    }
}
