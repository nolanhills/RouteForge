package com.routeforge.simulation;

import com.routeforge.simulation.IncidentEngine.Type;

import java.util.Objects;

/** Validated simulation balancing assumptions. Duration bounds are inclusive simulated milliseconds. */
public record IncidentConfig(Rule trafficCongestion, Rule roadClosure, Rule flatTire,
                             double sickDriverProbability, double vehicleBreakdownProbability) {
    private static final long MINUTE_MILLIS = 60_000;
    private static final IncidentConfig BASE = new IncidentConfig(
            new Rule(0.15, 3 * MINUTE_MILLIS, 15 * MINUTE_MILLIS),
            new Rule(0.02, 10 * MINUTE_MILLIS, 30 * MINUTE_MILLIS),
            new Rule(0.01, 20 * MINUTE_MILLIS, 45 * MINUTE_MILLIS),
            0.02, 0.005);

    public IncidentConfig {
        Objects.requireNonNull(trafficCongestion, "Traffic congestion settings are required.");
        Objects.requireNonNull(roadClosure, "Road closure settings are required.");
        Objects.requireNonNull(flatTire, "Flat tire settings are required.");
        validateProbability(sickDriverProbability);
        validateProbability(vehicleBreakdownProbability);
    }

    public IncidentConfig scaled(double multiplier) {
        if (!Double.isFinite(multiplier) || multiplier < 0) {
            throw new IllegalArgumentException("An incident probability multiplier must be finite and nonnegative.");
        }
        return new IncidentConfig(trafficCongestion.scaled(multiplier), roadClosure.scaled(multiplier),
                flatTire.scaled(multiplier), scale(sickDriverProbability, multiplier),
                scale(vehicleBreakdownProbability, multiplier));
    }

    /** Forces one type for an eligible driver or leg while preserving the default duration range. */
    public static IncidentConfig only(Type type) {
        Objects.requireNonNull(type, "An incident type is required.");
        return new IncidentConfig(
                BASE.trafficCongestion.withProbability(type == Type.TRAFFIC_CONGESTION ? 1 : 0),
                BASE.roadClosure.withProbability(type == Type.ROAD_CLOSURE ? 1 : 0),
                BASE.flatTire.withProbability(type == Type.FLAT_TIRE ? 1 : 0),
                type == Type.SICK_DRIVER ? 1 : 0, type == Type.VEHICLE_BREAKDOWN ? 1 : 0);
    }

    /** Upper bound for a driver's temporary delays, used to validate the simulation clock range. */
    public long maximumDelayMillis(long eligibleLegCount) {
        if (eligibleLegCount < 0) {
            throw new IllegalArgumentException("An eligible leg count cannot be negative.");
        }
        if (eligibleLegCount == 0 || sickDriverProbability == 1) {
            return 0;
        }
        long legDelay = Math.max(trafficCongestion.maximumEnabledDuration(), roadClosure.maximumEnabledDuration());
        return Math.addExact(Math.multiplyExact(legDelay, eligibleLegCount), flatTire.maximumEnabledDuration());
    }

    private static void validateProbability(double probability) {
        if (!Double.isFinite(probability) || probability < 0 || probability > 1) {
            throw new IllegalArgumentException("An incident probability must be between 0 and 1.");
        }
    }

    private static double scale(double probability, double multiplier) {
        return Math.min(1, probability * multiplier);
    }

    public record Rule(double probability, long minimumDurationMillis, long maximumDurationMillis) {
        public Rule {
            validateProbability(probability);
            if (minimumDurationMillis <= 0 || maximumDurationMillis < minimumDurationMillis) {
                throw new IllegalArgumentException("Incident duration bounds must be positive and in ascending order.");
            }
        }

        private Rule scaled(double multiplier) {
            return withProbability(scale(probability, multiplier));
        }

        private Rule withProbability(double probability) {
            return new Rule(probability, minimumDurationMillis, maximumDurationMillis);
        }

        private long maximumEnabledDuration() {
            return probability == 0 ? 0 : maximumDurationMillis;
        }
    }

    public enum Preset {
        INCIDENT_FREE(0), REALISTIC(1), CHALLENGING(2), STRESS_TEST(4);

        private final int multiplier;

        Preset(int multiplier) {
            this.multiplier = multiplier;
        }

        public int multiplier() {
            return multiplier;
        }

        public IncidentConfig config() {
            return BASE.scaled(multiplier);
        }
    }
}
