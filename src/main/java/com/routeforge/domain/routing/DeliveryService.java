package com.routeforge.domain.routing;

import java.time.Duration;

/** The fixed service time shared by planning estimates and simulated deliveries. */
public final class DeliveryService {
    public static final Duration DURATION = Duration.ofMinutes(3);

    private DeliveryService() {}
}
