package com.routeforge.simulation;

import com.routeforge.simulation.IncidentConfig.Rule;
import com.routeforge.provider.GeoPoint;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.SplittableRandom;
import java.util.UUID;

/** Samples a private schedule once. Travel offsets exclude service and never reach a leg's arrival. */
public final class IncidentEngine {
    private final long seed;
    private final IncidentConfig config;

    public IncidentEngine(long seed, IncidentConfig config) {
        this.seed = seed;
        this.config = Objects.requireNonNull(config, "Incident settings are required.");
    }

    DriverSchedule schedule(UUID driverId, List<Long> driveMillis) {
        Objects.requireNonNull(driverId, "An incident schedule needs a driver ID.");
        long totalDriveMillis = totalDrivingTime(driveMillis);
        List<List<ScheduledIncident>> legs = new ArrayList<>(driveMillis.size());
        if (driveMillis.isEmpty()) {
            return new DriverSchedule(false, legs);
        }

        SplittableRandom driverRandom = new SplittableRandom(seed ^ driverId.getMostSignificantBits());
        driverRandom = new SplittableRandom(driverRandom.nextLong() ^ driverId.getLeastSignificantBits());
        if (selected(driverRandom.split(), config.sickDriverProbability())) {
            return new DriverSchedule(true, Collections.nCopies(driveMillis.size(), List.of()));
        }

        SplittableRandom flatTireRandom = driverRandom.split();
        long flatTireOffset = sampleTravelOffset(flatTireRandom, config.flatTire().probability(), totalDriveMillis);
        long breakdownOffset = sampleTravelOffset(driverRandom.split(), config.vehicleBreakdownProbability(),
                totalDriveMillis);
        SplittableRandom trafficRandom = driverRandom.split();
        SplittableRandom closureRandom = driverRandom.split();
        long legStart = 0;
        for (long legDuration : driveMillis) {
            long legEnd = legStart + legDuration;
            legs.add(legDuration == 0 ? List.of() : scheduleLeg(legStart, legEnd, trafficRandom.split(),
                    closureRandom.split(), flatTireRandom, flatTireOffset, breakdownOffset));
            legStart = legEnd;
        }
        return new DriverSchedule(false, legs);
    }

    /** Replacement edges get edge-level rolls only. Driver-level rolls are fixed at shift start. */
    List<ScheduledIncident> replacementLeg(UUID driverId, GeoPoint origin, UUID destinationId, long driveMillis) {
        if (driveMillis == 0) return List.of();
        SplittableRandom random = new SplittableRandom(seed ^ driverId.getMostSignificantBits());
        random = new SplittableRandom(random.nextLong() ^ driverId.getLeastSignificantBits());
        random = new SplittableRandom(random.nextLong() ^ Double.doubleToLongBits(origin.latitude()));
        random = new SplittableRandom(random.nextLong() ^ Double.doubleToLongBits(origin.longitude()));
        random = new SplittableRandom(random.nextLong() ^ destinationId.getMostSignificantBits());
        random = new SplittableRandom(random.nextLong() ^ destinationId.getLeastSignificantBits());
        return scheduleLeg(0, driveMillis, random.split(), random.split(), random.split(), -1, -1);
    }

    private List<ScheduledIncident> scheduleLeg(long start, long end, SplittableRandom trafficRandom,
                                                SplittableRandom closureRandom, SplittableRandom flatTireRandom,
                                                long flatTireOffset, long breakdownOffset) {
        List<ScheduledIncident> incidents = new ArrayList<>(3);
        boolean traffic = selected(trafficRandom, config.trafficCongestion().probability());
        boolean closure = selected(closureRandom, config.roadClosure().probability());
        // An obstruction takes precedence over congestion on the same leg.
        if (closure) {
            incidents.add(temporary(Type.ROAD_CLOSURE, 0, config.roadClosure(), closureRandom));
        } else if (traffic) {
            incidents.add(temporary(Type.TRAFFIC_CONGESTION, 0, config.trafficCongestion(), trafficRandom));
        }
        if (breakdownOffset >= start && breakdownOffset < end) {
            incidents.add(new ScheduledIncident(Type.VEHICLE_BREAKDOWN, breakdownOffset - start, 0));
        }
        if (flatTireOffset >= start && flatTireOffset < end) {
            incidents.add(temporary(Type.FLAT_TIRE, flatTireOffset - start, config.flatTire(), flatTireRandom));
        }
        // Stable sort preserves the order above. A simultaneous breakdown takes precedence over a flat tire.
        incidents.sort(Comparator.comparingLong(ScheduledIncident::drivingOffsetMillis));
        return List.copyOf(incidents);
    }

    private static long totalDrivingTime(List<Long> driveMillis) {
        long total = 0;
        for (long duration : driveMillis) {
            if (duration < 0) {
                throw new IllegalArgumentException("Driving time must be nonnegative.");
            }
            total = Math.addExact(total, duration);
        }
        return total;
    }

    private static ScheduledIncident temporary(Type type, long offset, Rule rule, SplittableRandom random) {
        long range = rule.maximumDurationMillis() - rule.minimumDurationMillis() + 1;
        return new ScheduledIncident(type, offset, rule.minimumDurationMillis() + random.nextLong(range));
    }

    private static long sampleTravelOffset(SplittableRandom random, double probability, long travelMillis) {
        if (travelMillis == 0 || !selected(random, probability)) {
            return -1;
        }
        return random.nextLong(travelMillis);
    }

    private static boolean selected(SplittableRandom random, double probability) {
        return random.nextDouble() < probability;
    }

    public enum Type { TRAFFIC_CONGESTION, ROAD_CLOSURE, FLAT_TIRE, SICK_DRIVER, VEHICLE_BREAKDOWN }

    record DriverSchedule(boolean sick, List<List<ScheduledIncident>> legs) {
        DriverSchedule {
            legs = List.copyOf(legs);
        }
    }

    record ScheduledIncident(Type type, long drivingOffsetMillis, long durationMillis) {}
}
