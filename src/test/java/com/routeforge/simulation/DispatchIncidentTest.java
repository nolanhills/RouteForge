package com.routeforge.simulation;

import com.routeforge.provider.GeoPoint;
import com.routeforge.simulation.DispatchSimulation.Assignment;
import com.routeforge.simulation.DispatchSimulation.DriverState;
import com.routeforge.simulation.DispatchSimulation.EventType;
import com.routeforge.simulation.DispatchSimulation.IncidentStatus;
import com.routeforge.simulation.DispatchSimulation.Leg;
import com.routeforge.simulation.DispatchSimulation.Outcome;
import com.routeforge.simulation.DispatchSimulation.Scenario;
import com.routeforge.simulation.DispatchSimulation.Snapshot;
import com.routeforge.simulation.DispatchSimulation.Status;
import com.routeforge.simulation.DispatchSimulation.Stop;
import com.routeforge.simulation.IncidentConfig.Preset;
import com.routeforge.simulation.IncidentConfig.Rule;
import com.routeforge.simulation.IncidentEngine.Type;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.routeforge.simulation.DispatchSimulationTest.assertSameStateAtNewRevision;
import static org.junit.jupiter.api.Assertions.*;

class DispatchIncidentTest {
    private static final Stop DEPOT = new Stop(id(1), "Depot", new GeoPoint(0, 0));
    private static final Stop NORTH = new Stop(id(2), "North", new GeoPoint(1, 0));
    private static final Stop EAST = new Stop(id(3), "East", new GeoPoint(0, 1));
    private static final Rule OFF = new Rule(0, 1, 1);
    private static final long SERVICE = 180_000;
    private static final long SEED = 571L;

    @Test
    void congestionMovesContinuouslyAndParallelDriverDelaysAreNotAddedToTheShiftClock() {
        var simulation = run(new IncidentConfig(new Rule(1, 60_000, 60_000), OFF, OFF, 0, 0),
                route(4, NORTH, 60_000, 60_000), route(5, EAST, 60_000, 60_000));
        assertTrue(simulation.snapshot().incidents().isEmpty());
        simulation.start();
        assertEquals(2, simulation.snapshot().activeIncidents());
        assertEquals(DriverState.DELAYED, first(simulation).state());
        assertEquals(360_000, first(simulation).estimatedCompletionMillis());
        simulation.advance(30_000);
        assertEquals(.25, first(simulation).position().latitude(), 1e-9);
        simulation.advance(30_000);
        assertEquals(.5, first(simulation).position().latitude(), 1e-9);
        simulation.advance(60_000);
        assertEquals(DriverState.SERVICING, first(simulation).state());
        assertEquals(2, simulation.snapshot().resolvedIncidents());
        simulation.advance(SERVICE - 1);
        assertEquals(0, simulation.snapshot().completedStops());
        simulation.advance(1);
        assertEquals(2, simulation.snapshot().completedStops());
        assertEquals(DriverState.DELAYED, first(simulation).state());
        assertEquals(420_000, first(simulation).estimatedCompletionMillis());
        simulation.advance(Long.MAX_VALUE);
        var summary = simulation.snapshot().summary();
        assertEquals(420_000, summary.elapsedMillis());
        assertEquals(300_000, summary.plannedCompletionMillis());
        assertEquals(120_000, summary.completionDifferenceMillis());
        assertEquals(240_000, summary.incidentDelayMillis());
        assertEquals(4, summary.incidentCount());
        assertEquals(Map.of(Type.TRAFFIC_CONGESTION, 4), summary.incidentsByType());
        assertEquals(2, summary.driversReturned());
        assertEquals(Outcome.COMPLETE, summary.outcome());
    }

    @Test
    void aClosureTakesPrecedenceAndTemporarilyStopsEachPositiveLegIncludingReturn() {
        var simulation = run(new IncidentConfig(new Rule(1, 2, 2), new Rule(1, 3, 3), OFF, 0, 0),
                route(4, NORTH, 10, 10));
        simulation.start();
        assertEquals(DriverState.IMMOBILIZED, first(simulation).state());
        assertEquals(DEPOT.position(), first(simulation).position());
        assertEquals(3L, simulation.snapshot().incidents().getFirst().recoveryAtMillis());
        simulation.advance(2);
        assertEquals(DEPOT.position(), first(simulation).position());
        simulation.advance(1);
        assertEquals(DriverState.EN_ROUTE, first(simulation).state());
        simulation.advance(5);
        assertEquals(.5, first(simulation).position().latitude(), 1e-9);
        simulation.advance(5 + SERVICE);
        assertEquals(DriverState.IMMOBILIZED, first(simulation).state());
        assertEquals(NORTH.position(), first(simulation).position());
        assertEquals(DEPOT, first(simulation).destination());
        simulation.advance(Long.MAX_VALUE);
        var summary = simulation.snapshot().summary();
        assertEquals(Map.of(Type.ROAD_CLOSURE, 2), summary.incidentsByType());
        assertEquals(6, summary.incidentDelayMillis());
        assertEquals(1, summary.driversReturned());
    }

    @Test
    void flatTireFreezesTheRoadPositionAndRecoveryLeavesTheFullTravelAndServiceToFinish() {
        var config = new IncidentConfig(OFF, OFF, new Rule(1, 500, 500), 0, 0);
        var assignment = route(4, NORTH, 60_000, 0);
        var simulation = run(config, assignment);
        long at = new IncidentEngine(SEED, config).schedule(assignment.driverId(), List.of(60_000L, 0L))
                .legs().getFirst().getFirst().drivingOffsetMillis();
        assertTrue(at > 0 && at < 60_000);
        simulation.start();
        simulation.advance(at - 1);
        assertTrue(simulation.snapshot().incidents().isEmpty());
        assertEquals(60_000 + SERVICE, first(simulation).estimatedCompletionMillis());
        simulation.advance(1);
        var stoppedAt = first(simulation).position();
        assertEquals((double) at / 60_000, stoppedAt.latitude(), 1e-9);
        assertEquals(DriverState.IMMOBILIZED, first(simulation).state());
        assertEquals(at + 500, simulation.snapshot().incidents().getFirst().recoveryAtMillis());
        simulation.advance(499);
        assertEquals(stoppedAt, first(simulation).position());
        simulation.advance(1);
        assertEquals(stoppedAt, first(simulation).position());
        assertEquals(DriverState.EN_ROUTE, first(simulation).state());
        assertEquals(IncidentStatus.RESOLVED, simulation.snapshot().incidents().getFirst().status());
        simulation.advance(60_000 - at - 1);
        assertEquals(DriverState.EN_ROUTE, first(simulation).state());
        simulation.advance(1);
        assertEquals(DriverState.SERVICING, first(simulation).state());
        simulation.advance(SERVICE - 1);
        assertEquals(0, simulation.snapshot().completedStops());
        simulation.advance(1);
        assertEquals(1, simulation.snapshot().completedStops());
        assertEquals(500, simulation.snapshot().summary().incidentDelayMillis());
    }

    @Test
    void sicknessPreventsDepartureAndLeavesAllDeliveriesAssignedWithoutAFalseReturn() {
        var simulation = run(IncidentConfig.only(Type.SICK_DRIVER),
                route(4, NORTH, 60_000, 60_000), new Assignment(id(5), "Idle", List.of()));
        simulation.start();
        var blocked = simulation.snapshot();
        assertEquals(Status.INTERVENTION_REQUIRED, blocked.status());
        assertEquals(0, blocked.elapsedMillis());
        assertEquals(List.of(EventType.SHIFT_STARTED, EventType.INCIDENT_OCCURRED, EventType.DRIVER_IDLE,
                EventType.SHIFT_INTERVENTION_REQUIRED), blocked.events().stream().map(event -> event.type()).toList());
        assertEquals(IncidentStatus.REQUIRES_INTERVENTION, blocked.incidents().getFirst().status());
        assertEquals(0, blocked.incidents().getFirst().occurredAtMillis());
        assertNull(blocked.incidents().getFirst().recoveryAtMillis());
        assertEquals(DriverState.UNAVAILABLE, first(simulation).state());
        assertEquals(DEPOT.position(), first(simulation).position());
        assertEquals(List.of(NORTH.id()), first(simulation).remainingStopIds());
        assertNull(first(simulation).estimatedCompletionMillis());
        assertNull(first(simulation).finishedAtMillis());
        var finished = finishStranded(simulation);
        assertEquals(0, finished.summary().driversReturned());
        assertEquals(1, finished.summary().undeliveredStops());
        assertEquals(1, finished.summary().unavailableDrivers());
        assertEquals(Outcome.INCOMPLETE, finished.summary().outcome());
        assertNull(finished.summary().completionDifferenceMillis());
    }

    @Test
    void aBreakdownLeavesOutstandingWorkWhileTheOtherDriverFinishesIndependently() {
        var simulation = run(IncidentConfig.only(Type.VEHICLE_BREAKDOWN),
                route(4, NORTH, 60_000, 0), route(5, EAST, 0, 0));
        simulation.start();
        simulation.advance(60_000);
        assertEquals(DriverState.UNAVAILABLE, first(simulation).state());
        assertEquals(DriverState.SERVICING, simulation.snapshot().drivers().getLast().state());
        assertEquals(Status.RUNNING, simulation.snapshot().status());
        var stranded = first(simulation).position();
        simulation.advance(Long.MAX_VALUE);
        var summary = finishStranded(simulation).summary();
        assertEquals(stranded, first(simulation).position());
        assertEquals(SERVICE, summary.elapsedMillis());
        assertEquals(1, summary.completedStops());
        assertEquals(1, summary.undeliveredStops());
        assertEquals(1, summary.driversReturned());
        assertEquals(Map.of(Type.VEHICLE_BREAKDOWN, 1), summary.incidentsByType());
        assertEquals(0, summary.incidentDelayMillis());
        assertEquals(Outcome.INCOMPLETE, summary.outcome());
    }

    @Test
    void aBreakdownOneMillisecondBeforeDepotReturnKeepsCompletedServiceAndPreventsReturn() {
        var simulation = run(IncidentConfig.only(Type.VEHICLE_BREAKDOWN), route(4, NORTH, 0, 1));
        simulation.start();
        simulation.advance(SERVICE - 1);
        assertEquals(DriverState.SERVICING, first(simulation).state());
        assertTrue(simulation.snapshot().incidents().isEmpty());
        simulation.advance(1);
        var finished = simulation.snapshot();
        assertEquals(SERVICE, finished.incidents().getFirst().occurredAtMillis());
        assertEquals(List.of(NORTH.id()), first(simulation).completedStopIds());
        assertEquals(NORTH.position(), first(simulation).position());
        assertEquals(0, finished.summary().undeliveredStops());
        assertEquals(0, finished.summary().driversReturned());
        assertEquals(Outcome.INCOMPLETE, finished.summary().outcome());
        simulation.advance(Long.MAX_VALUE);
        assertEquals(finished, simulation.snapshot());
    }

    @Test
    void replayPreservesIncidentOutcomesAcrossTickSizesSpeedsPauseAndReset() {
        var config = new IncidentConfig(new Rule(1, 5_000, 7_000), OFF, new Rule(1, 20_000, 30_000), 0, 0);
        var assignments = new Assignment[]{route(4, NORTH, 60_000, 60_000), route(5, EAST, 30_000, 9_000)};
        var simulation = run(config, assignments);
        var original = simulation.snapshot();
        simulation.setSpeed(60);
        simulation.start();
        simulation.advance(Long.MAX_VALUE);
        var fast = simulation.snapshot();
        assertEquals(6, fast.summary().incidentCount());
        simulation.reset();
        assertSameStateAtNewRevision(original, simulation.snapshot());
        simulation.start();
        simulation.advance(15_000);
        simulation.pause();
        var paused = simulation.snapshot();
        simulation.advance(Long.MAX_VALUE);
        assertEquals(paused, simulation.snapshot());
        simulation.setSpeed(5);
        simulation.resume();
        for (int tick = 0; tick < 200 && simulation.snapshot().status() == Status.RUNNING; tick++) {
            simulation.advance(491);
        }
        var replay = simulation.snapshot();
        assertEquals(Status.COMPLETED, replay.status());
        assertEquals(fast.incidents(), replay.incidents());
        assertEquals(fast.drivers(), replay.drivers());
        assertEquals(fast.summary(), replay.summary());
        var controls = Set.of(EventType.SHIFT_PAUSED, EventType.SHIFT_RESUMED, EventType.SPEED_CHANGED);
        assertEquals(fast.events(), replay.events().stream().filter(event -> !controls.contains(event.type())).toList());
    }

    @Test
    void simultaneousBreakdownSuppressesFlatTire() {
        var config = new IncidentConfig(new Rule(1, 100, 100), OFF, new Rule(1, 10, 10), 0, 1);
        var simulation = run(config, route(4, NORTH, 1, 0));
        simulation.start();
        var summary = finishStranded(simulation).summary();
        assertEquals(Map.of(Type.TRAFFIC_CONGESTION, 1, Type.VEHICLE_BREAKDOWN, 1), summary.incidentsByType());
        assertEquals(0, summary.incidentDelayMillis());
        assertEquals(0, simulation.snapshot().activeIncidents());
    }

    @Test
    void interruptedCongestionCountsOnlyTheDelayIncurredUpToTheBreakdown() {
        var config = new IncidentConfig(new Rule(1, 60_000, 60_000), OFF, OFF, 0, 1);
        var assignment = route(4, NORTH, 60_000, 0);
        long drivingOffset = new IncidentEngine(SEED, config)
                .schedule(assignment.driverId(), List.of(60_000L, 0L)).legs().getFirst().getLast().drivingOffsetMillis();
        assertTrue(drivingOffset > 0 && drivingOffset < 60_000);
        var simulation = run(config, assignment);
        simulation.start();
        simulation.advance(drivingOffset * 2 - 1);
        assertEquals(DriverState.DELAYED, first(simulation).state());
        simulation.advance(1);
        var finished = finishStranded(simulation);
        assertEquals(DriverState.UNAVAILABLE, first(simulation).state());
        assertEquals((double) drivingOffset / 60_000, first(simulation).position().latitude(), 1e-9);
        assertEquals(IncidentStatus.RESOLVED, finished.incidents().getFirst().status());
        assertEquals(IncidentStatus.REQUIRES_INTERVENTION, finished.incidents().getLast().status());
        assertEquals(drivingOffset, finished.summary().incidentDelayMillis());
        assertEquals(drivingOffset * 2, finished.summary().elapsedMillis());
    }

    @Test
    void presetChangesAreLockedUntilResetAndResetRetainsSettings() {
        var simulation = new DispatchSimulation(scenario(route(4, NORTH, 60_000, 60_000)),
                Preset.INCIDENT_FREE, SEED);
        simulation.configureIncidents(Preset.CHALLENGING, Long.MIN_VALUE, null);
        simulation.start();
        assertThrows(IllegalStateException.class, simulation::newSeed);
        assertThrows(IllegalStateException.class,
                () -> simulation.configureIncidents(Preset.REALISTIC, null, null));
        simulation.reset();
        assertEquals(Preset.CHALLENGING, simulation.snapshot().preset());
        assertEquals(Long.toString(Long.MIN_VALUE), simulation.snapshot().seed());
        simulation.newSeed();
        assertNotEquals(Long.toString(Long.MIN_VALUE), simulation.snapshot().seed());
        assertEquals(Preset.CHALLENGING, simulation.snapshot().preset());
    }

    private static DispatchSimulation.Driver first(DispatchSimulation simulation) {
        return simulation.snapshot().drivers().getFirst();
    }

    private static Snapshot finishStranded(DispatchSimulation simulation) {
        var blocked = simulation.snapshot();
        assertEquals(Status.INTERVENTION_REQUIRED, blocked.status());
        assertNull(blocked.summary());
        simulation.terminate(blocked.revision());
        var finished = simulation.snapshot();
        assertEquals(Status.COMPLETED, finished.status());
        assertEquals(blocked.elapsedMillis(), finished.elapsedMillis());
        assertEquals(EventType.SHIFT_TERMINATED, finished.events().getLast().type());
        return finished;
    }

    private static DispatchSimulation run(IncidentConfig config, Assignment... assignments) {
        return new DispatchSimulation(scenario(assignments), config, SEED);
    }

    private static Scenario scenario(Assignment... assignments) {
        return new Scenario(id(6), "Lunch", DEPOT, List.of(assignments));
    }

    private static Assignment route(long id, Stop stop, long outbound, long returnMillis) {
        return new Assignment(id(id), "Driver " + id, List.of(
                new Leg(stop, outbound, 1_000, List.of(DEPOT.position(), stop.position())),
                new Leg(DEPOT, returnMillis, 1_000, List.of(stop.position(), DEPOT.position()))));
    }

    private static UUID id(long id) {
        return new UUID(0, id);
    }
}
