package com.routeforge.simulation;

import com.routeforge.simulation.IncidentConfig.Preset;
import com.routeforge.simulation.IncidentConfig.Rule;
import com.routeforge.simulation.IncidentEngine.DriverSchedule;
import com.routeforge.simulation.IncidentEngine.ScheduledIncident;
import com.routeforge.simulation.IncidentEngine.Type;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IncidentEngineTest {
    private static final long MINUTE = 60_000;
    private static final UUID DRIVER = new UUID(0, 1);
    private static final Rule OFF = new Rule(0, 1, 1);
    private static final Rule ON = new Rule(1, 1, 1);

    @Test
    void validatesProbabilitiesDurationBoundsAndScaling() {
        for (double invalid : List.of(-0.001, 1.001, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException.class, () -> new Rule(invalid, 1, 2));
            assertThrows(IllegalArgumentException.class, () -> new IncidentConfig(OFF, OFF, OFF, invalid, 0));
            assertThrows(IllegalArgumentException.class, () -> new IncidentConfig(OFF, OFF, OFF, 0, invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> new Rule(1, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new Rule(1, 2, 1));
        assertThrows(IllegalArgumentException.class, () -> Preset.REALISTIC.config().scaled(-1));
        assertThrows(IllegalArgumentException.class, () -> Preset.REALISTIC.config().scaled(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> Preset.REALISTIC.config().scaled(Double.POSITIVE_INFINITY));

        IncidentConfig base = Preset.REALISTIC.config();
        assertEquals(new Rule(.15, 3 * MINUTE, 15 * MINUTE), base.trafficCongestion());
        assertEquals(new Rule(.02, 10 * MINUTE, 30 * MINUTE), base.roadClosure());
        assertEquals(new Rule(.01, 20 * MINUTE, 45 * MINUTE), base.flatTire());
        assertEquals(.02, base.sickDriverProbability());
        assertEquals(.005, base.vehicleBreakdownProbability());
        assertEquals(105 * MINUTE, base.maximumDelayMillis(2));
        assertEquals(0, base.maximumDelayMillis(0));
        assertEquals(0, Preset.INCIDENT_FREE.config().maximumDelayMillis(12));

        for (Preset preset : Preset.values()) {
            IncidentConfig scaled = preset.config();
            int multiplier = preset.multiplier();
            assertEquals(.15 * multiplier, scaled.trafficCongestion().probability());
            assertEquals(.02 * multiplier, scaled.roadClosure().probability());
            assertEquals(.01 * multiplier, scaled.flatTire().probability());
            assertEquals(.02 * multiplier, scaled.sickDriverProbability());
            assertEquals(.005 * multiplier, scaled.vehicleBreakdownProbability());
            assertEquals(base.trafficCongestion().minimumDurationMillis(), scaled.trafficCongestion().minimumDurationMillis());
            assertEquals(base.flatTire().maximumDurationMillis(), scaled.flatTire().maximumDurationMillis());
        }
        IncidentConfig saturated = new IncidentConfig(ON, ON, ON, 1, 1).scaled(4);
        assertEquals(new IncidentConfig(ON, ON, ON, 1, 1), saturated);
    }

    @Test
    void schedulesOnlyAssignedDriversAndPositiveTravelLegsWithClosurePrecedence() {
        IncidentEngine engine = new IncidentEngine(42, new IncidentConfig(ON, ON, OFF, 0, 0));
        assertEquals(new DriverSchedule(false, List.of()), engine.schedule(DRIVER, List.of()));

        // A zero-duration intermediate leg is ineligible. The final positive leg models the depot return.
        DriverSchedule schedule = engine.schedule(DRIVER, List.of(30L, 0L, 20L));
        ScheduledIncident closure = new ScheduledIncident(Type.ROAD_CLOSURE, 0, 1);
        assertEquals(List.of(List.of(closure), List.of(), List.of(closure)), schedule.legs());

        IncidentEngine sick = new IncidentEngine(42, new IncidentConfig(ON, ON, ON, 1, 1));
        assertFalse(sick.schedule(DRIVER, List.of()).sick());
        assertEquals(new DriverSchedule(true, List.of(List.of(), List.of())),
                sick.schedule(DRIVER, List.of(1L, 1L)));
        assertTrue(sick.schedule(DRIVER, List.of(0L, 0L)).sick());
    }

    @Test
    void samplesAtMostOneFlatTireAndBreakdownWithinTravelAtReproducibleOffsets() {
        IncidentConfig settings = new IncidentConfig(OFF, OFF, ON, 0, 1);
        assertEquals(List.of(List.of(), List.of()),
                new IncidentEngine(12, settings).schedule(DRIVER, List.of(0L, 0L)).legs());

        List<Long> driveMillis = List.of(1L, 0L, 1L, 1L);
        boolean sawReturn = false;
        for (long seed = 0; seed < 40; seed++) {
            DriverSchedule first = new IncidentEngine(seed, settings).schedule(DRIVER, driveMillis);
            assertEquals(first, new IncidentEngine(seed, settings).schedule(DRIVER, driveMillis));
            assertTrue(first.legs().get(1).isEmpty());
            List<ScheduledIncident> incidents = first.legs().stream().flatMap(List::stream).toList();
            assertEquals(1, incidents.stream().filter(i -> i.type() == Type.FLAT_TIRE).count());
            assertEquals(1, incidents.stream().filter(i -> i.type() == Type.VEHICLE_BREAKDOWN).count());
            assertTrue(incidents.stream().allMatch(i -> i.drivingOffsetMillis() == 0));
            first.legs().stream().filter(leg -> leg.size() == 2).forEach(leg ->
                    assertEquals(List.of(Type.VEHICLE_BREAKDOWN, Type.FLAT_TIRE),
                            leg.stream().map(ScheduledIncident::type).toList()));
            sawReturn |= !first.legs().getLast().isEmpty();
        }
        assertTrue(sawReturn);

        List<Long> longerLegs = List.of(600_000L, 1_000_000L);
        assertNotEquals(new IncidentEngine(12, settings).schedule(DRIVER, longerLegs),
                new IncidentEngine(13, settings).schedule(DRIVER, longerLegs));
    }

    @Test
    void samplesInclusiveDurationBoundsAndKeepsOtherTypeStreamsIndependent() {
        Rule variableTire = new Rule(1, 14, 15);
        IncidentConfig tiresOnly = new IncidentConfig(OFF, OFF, variableTire, 0, 0);
        IncidentConfig both = new IncidentConfig(ON, OFF, variableTire, 0, 0);
        List<Long> travel = List.of(234L, 75L);
        boolean sawLower = false;
        boolean sawUpper = false;
        for (long seed = 0; seed < 40; seed++) {
            ScheduledIncident tire = find(Type.FLAT_TIRE, new IncidentEngine(seed, tiresOnly).schedule(DRIVER, travel));
            assertEquals(tire, find(Type.FLAT_TIRE, new IncidentEngine(seed, both).schedule(DRIVER, travel)));
            sawLower |= tire.durationMillis() == 14;
            sawUpper |= tire.durationMillis() == 15;
        }
        assertTrue(sawLower && sawUpper);
    }

    private static ScheduledIncident find(Type type, DriverSchedule schedule) {
        return schedule.legs().stream().flatMap(List::stream).filter(incident -> incident.type() == type)
                .findFirst().orElseThrow();
    }
}
