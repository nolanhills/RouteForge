package com.routeforge.simulation;

import com.routeforge.provider.GeoPoint;
import com.routeforge.simulation.DispatchSimulation.Assignment;
import com.routeforge.simulation.DispatchSimulation.Driver;
import com.routeforge.simulation.DispatchSimulation.DriverState;
import com.routeforge.simulation.DispatchSimulation.Event;
import com.routeforge.simulation.DispatchSimulation.EventType;
import com.routeforge.simulation.DispatchSimulation.Leg;
import com.routeforge.simulation.DispatchSimulation.Outcome;
import com.routeforge.simulation.DispatchSimulation.Scenario;
import com.routeforge.simulation.DispatchSimulation.Snapshot;
import com.routeforge.simulation.DispatchSimulation.Status;
import com.routeforge.simulation.DispatchSimulation.Stop;
import com.routeforge.simulation.DispatchSimulation.Summary;
import com.routeforge.simulation.IncidentConfig.Preset;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DispatchSimulationTest {
    private static final Stop DEPOT = new Stop(id(1), "Depot", new GeoPoint(0, 0));
    private static final Stop LUNCH = new Stop(id(2), "Lunch delivery", new GeoPoint(3, 1));
    private static final Stop FRONT_DESK = new Stop(id(3), "Front desk", new GeoPoint(1, 0));
    private static final GeoPoint CORNER = new GeoPoint(0, 1);
    private static final GeoPoint SNAPPED_DEPOT = new GeoPoint(0.001, 0);
    private static final Assignment AMY = new Assignment(id(4), "Amy", List.of(
            new Leg(LUNCH, 20_000, 100, List.of(DEPOT.position(), CORNER, LUNCH.position())),
            new Leg(DEPOT, 40_000, 160, List.of(LUNCH.position(), SNAPPED_DEPOT))));
    private static final Assignment BEN = new Assignment(id(5), "Ben", List.of(
            new Leg(FRONT_DESK, 20_000, 120, List.of(DEPOT.position(), FRONT_DESK.position())),
            new Leg(DEPOT, 65_000, 220, List.of(FRONT_DESK.position(), DEPOT.position()))));
    private static final Assignment CAM = new Assignment(id(6), "Cam", List.of());

    @Test
    void advancesOneVirtualClockAtEachSupportedSpeed() {
        DispatchSimulation simulation = forAssignments(AMY);
        simulation.advance(60_000);
        assertEquals(0, simulation.snapshot().elapsedMillis());

        for (int speed : List.of(1, 5, 10, 30, 60)) {
            simulation.reset();
            simulation.setSpeed(speed);
            simulation.start();
            simulation.advance(250);
            assertEquals(250L * speed, simulation.snapshot().elapsedMillis());
            assertEquals(speed, simulation.snapshot().speed());
            assertEquals(DriverState.EN_ROUTE, firstDriver(simulation).state());
        }
    }

    @Test
    void appliesSpeedChangesProspectivelyAndFreezesDriversDuringPause() {
        DispatchSimulation simulation = forAssignments(AMY);
        simulation.start();
        simulation.advance(2_000);
        simulation.setSpeed(5);
        simulation.advance(3_000);
        assertEquals(17_000, simulation.snapshot().elapsedMillis());

        simulation.pause();
        Snapshot paused = simulation.snapshot();
        simulation.advance(1_000_000);
        assertEquals(paused, simulation.snapshot());
        simulation.setSpeed(10);
        assertEquals(Status.PAUSED, simulation.snapshot().status());
        assertEquals(paused.drivers(), simulation.snapshot().drivers());

        simulation.resume();
        simulation.advance(300);
        assertEquals(20_000, simulation.snapshot().elapsedMillis());
        assertEquals(DriverState.SERVICING, firstDriver(simulation).state());
        assertEquals(List.of(2_000L, 17_000L), simulation.snapshot().events().stream()
                .filter(event -> event.type() == EventType.SPEED_CHANGED).map(Event::elapsedMillis).toList());
    }

    @Test
    void returnsReadyStateWithOriginalRoutesWhenReset() {
        DispatchSimulation simulation = forAssignments(AMY);
        Snapshot ready = simulation.snapshot();
        assertEquals(Status.READY, ready.status());
        assertEquals(DriverState.READY, firstDriver(simulation).state());
        assertEquals(LUNCH, firstDriver(simulation).destination());
        simulation.start();
        simulation.setSpeed(10);
        simulation.advance(20_500);
        simulation.pause();
        assertEquals(1, simulation.snapshot().completedStops());

        simulation.reset();
        assertSameStateAtNewRevision(ready, simulation.snapshot());
        simulation.start();
        simulation.advance(Long.MAX_VALUE);
        assertEquals(Status.COMPLETED, simulation.snapshot().status());
        simulation.reset();
        assertSameStateAtNewRevision(ready, simulation.snapshot());
    }

    @Test
    void holdsEachDeliveryForThreeMinutesAndFinishesAfterTheDepotReturn() {
        DispatchSimulation simulation = forAssignments(AMY);
        assertEquals(240_000, firstDriver(simulation).estimatedCompletionMillis());
        assertEquals(DEPOT.position(), firstDriver(simulation).position());
        simulation.start();
        simulation.advance(19_999);
        assertEquals(DriverState.EN_ROUTE, firstDriver(simulation).state());
        assertEquals(List.of(LUNCH.id()), firstDriver(simulation).remainingStopIds());

        simulation.advance(1);
        assertEquals(DriverState.SERVICING, firstDriver(simulation).state());
        assertEquals(LUNCH.position(), firstDriver(simulation).position());
        simulation.advance(179_999);
        assertEquals(DriverState.SERVICING, firstDriver(simulation).state());
        assertEquals(0, simulation.snapshot().completedStops());

        simulation.advance(1);
        assertEquals(DriverState.EN_ROUTE, firstDriver(simulation).state());
        assertEquals(DEPOT, firstDriver(simulation).destination());
        assertEquals(List.of(LUNCH.id()), firstDriver(simulation).completedStopIds());
        assertTrue(firstDriver(simulation).remainingStopIds().isEmpty());
        assertEquals(1, simulation.snapshot().completedStops());
        assertNull(simulation.snapshot().summary());

        simulation.advance(39_999);
        assertEquals(Status.RUNNING, simulation.snapshot().status());
        simulation.advance(55_000);
        Snapshot completed = simulation.snapshot();
        assertEquals(Status.COMPLETED, completed.status());
        assertEquals(240_000, completed.elapsedMillis());
        assertEquals(Long.valueOf(240_000), firstDriver(simulation).finishedAtMillis());
        assertEquals(DriverState.FINISHED, firstDriver(simulation).state());
        assertEquals(SNAPPED_DEPOT, firstDriver(simulation).position());
        assertNull(firstDriver(simulation).destination());
        assertEquals(cleanSummary(240_000, 1, 60_000, 260, 1, 1), completed.summary());
        assertEquals(List.of(0L, 0L, 20_000L, 200_000L, 200_000L, 240_000L, 240_000L),
                completed.events().stream().map(Event::elapsedMillis).toList());
        assertEquals(EventType.SHIFT_COMPLETED, completed.events().getLast().type());
        simulation.advance(99_000);
        assertEquals(completed, simulation.snapshot());
    }

    @Test
    void servesMultipleStopsInTheirAssignedOrder() {
        Assignment twoDeliveries = new Assignment(AMY.driverId(), AMY.name(), List.of(
                AMY.legs().getFirst(), new Leg(FRONT_DESK, 30_000, 170,
                List.of(LUNCH.position(), FRONT_DESK.position())), BEN.legs().getLast()));
        DispatchSimulation simulation = forAssignments(twoDeliveries);
        simulation.start();
        simulation.advance(200_000);
        assertEquals(FRONT_DESK, firstDriver(simulation).destination());
        assertEquals(List.of(LUNCH.id()), firstDriver(simulation).completedStopIds());
        assertEquals(List.of(FRONT_DESK.id()), firstDriver(simulation).remainingStopIds());

        simulation.advance(30_000);
        assertEquals(DriverState.SERVICING, firstDriver(simulation).state());
        simulation.advance(180_000);
        assertEquals(DEPOT, firstDriver(simulation).destination());
        assertEquals(List.of(LUNCH.id(), FRONT_DESK.id()), firstDriver(simulation).completedStopIds());
        assertEquals(475_000, firstDriver(simulation).estimatedCompletionMillis());
    }

    @Test
    void advancesDriversConcurrentlyAndKeepsUnassignedDriversAtTheDepot() {
        DispatchSimulation simulation = forAssignments(AMY, BEN, CAM);
        simulation.start();
        simulation.advance(20_000);
        List<Driver> fleet = simulation.snapshot().drivers();
        assertEquals(List.of(DriverState.SERVICING, DriverState.SERVICING, DriverState.FINISHED),
                fleet.stream().map(Driver::state).toList());
        assertEquals(DEPOT.position(), fleet.getLast().position());
        assertEquals(Long.valueOf(0), fleet.getLast().finishedAtMillis());
        assertTrue(fleet.getLast().remainingStopIds().isEmpty());
        assertEquals(List.of(AMY.driverId(), BEN.driverId()), simulation.snapshot().events().stream()
                .filter(event -> event.type() == EventType.SERVICE_STARTED).map(Event::driverId).toList());

        simulation.advance(220_000);
        assertEquals(Status.RUNNING, simulation.snapshot().status());
        assertEquals(2, simulation.snapshot().completedStops());
        assertEquals(DriverState.FINISHED, firstDriver(simulation).state());
        assertEquals(DriverState.EN_ROUTE, simulation.snapshot().drivers().get(1).state());

        simulation.advance(25_000);
        assertEquals(Status.COMPLETED, simulation.snapshot().status());
        assertEquals(cleanSummary(265_000, 2, 145_000, 600, 2, 3), simulation.snapshot().summary());
    }

    @Test
    void producesIdenticalResultsWithDifferentTickSizes() {
        DispatchSimulation fine = forAssignments(AMY, BEN, CAM);
        DispatchSimulation coarse = forAssignments(AMY, BEN, CAM);
        fine.start();
        coarse.start();
        for (int tick = 0; tick < 250; tick++) {
            fine.advance(1_111);
        }
        coarse.advance(Long.MAX_VALUE);

        assertEquals(Status.COMPLETED, fine.snapshot().status());
        assertEquals(fine.snapshot(), coarse.snapshot());
    }

    @Test
    void handlesZeroTimeLegsAndAllIdleAssignmentsWithoutRemainingEvents() {
        var instant = new Assignment(AMY.driverId(), AMY.name(), List.of(
                new Leg(LUNCH, 0, 0, List.of(LUNCH.position(), LUNCH.position())),
                new Leg(DEPOT, 0, 0, List.of(DEPOT.position(), DEPOT.position()))));
        DispatchSimulation simulation = forAssignments(instant);
        simulation.start();
        assertEquals(DriverState.SERVICING, firstDriver(simulation).state());
        simulation.advance(180_000);
        assertEquals(cleanSummary(180_000, 1, 0, 0, 1, 1), simulation.snapshot().summary());

        DispatchSimulation idle = forAssignments(CAM);
        idle.start();
        assertEquals(DriverState.FINISHED, firstDriver(idle).state());
        assertEquals(cleanSummary(0, 0, 0, 0, 0, 1), idle.snapshot().summary());
    }

    @Test
    void rejectsInvalidCommandsAndDuplicateStartWithoutChangingState() {
        DispatchSimulation simulation = forAssignments(AMY);
        Snapshot ready = simulation.snapshot();
        assertThrows(IllegalStateException.class, simulation::pause);
        assertThrows(IllegalStateException.class, simulation::resume);
        assertThrows(IllegalArgumentException.class, () -> simulation.setSpeed(20));
        assertThrows(IllegalArgumentException.class, () -> simulation.advance(-1));
        assertEquals(ready, simulation.snapshot());

        simulation.start();
        Snapshot running = simulation.snapshot();
        assertThrows(IllegalStateException.class, simulation::start);
        assertThrows(IllegalStateException.class, simulation::resume);
        assertEquals(running, simulation.snapshot());
        simulation.pause();
        assertThrows(IllegalStateException.class, simulation::start);
        simulation.resume();
        simulation.advance(300_000);
        Snapshot completed = simulation.snapshot();
        assertThrows(IllegalStateException.class, simulation::start);
        assertThrows(IllegalStateException.class, () -> simulation.setSpeed(5));
        assertEquals(completed, simulation.snapshot());
    }

    @Test
    void copiesRouteInputsAndRejectsMissingOrInvalidAssignments() {
        List<GeoPoint> points = new ArrayList<>(AMY.legs().getFirst().coordinates());
        Leg leg = new Leg(LUNCH, 20_000, 100, points);
        List<Leg> legs = new ArrayList<>(List.of(leg, AMY.legs().getLast()));
        Assignment assignment = new Assignment(AMY.driverId(), AMY.name(), legs);
        List<Assignment> assignments = new ArrayList<>(List.of(assignment));
        Scenario scenario = new Scenario(id(7), "Lunch shift", DEPOT, assignments);
        DispatchSimulation simulation = new DispatchSimulation(scenario, Preset.INCIDENT_FREE, 0);
        points.clear();
        legs.clear();
        assignments.clear();
        simulation.start();
        simulation.advance(240_000);
        assertEquals(List.of(AMY), scenario.assignments());
        assertEquals(1, simulation.snapshot().completedStops());
        assertThrows(UnsupportedOperationException.class, () -> simulation.snapshot().events().clear());
        assertThrows(IllegalArgumentException.class, () -> forAssignments(AMY, AMY));
        assertThrows(IllegalArgumentException.class, () -> forAssignments());
        assertThrows(IllegalArgumentException.class, () -> forAssignments(
                new Assignment(BEN.driverId(), BEN.name(), AMY.legs()), AMY));
        assertThrows(IllegalArgumentException.class, () -> forAssignments(
                new Assignment(AMY.driverId(), AMY.name(), List.of(leg))));
        assertThrows(IllegalArgumentException.class, () -> new Leg(LUNCH, 1, 1, List.of(LUNCH.position())));
        assertThrows(IllegalArgumentException.class, () -> new Leg(LUNCH, -1, 1, leg.coordinates()));
    }

    @Test
    void samplesTheRoadGeometryByLengthInsteadOfConnectingStopsDirectly() {
        DispatchSimulation simulation = forAssignments(AMY);
        simulation.start();
        simulation.advance(5_000);
        assertPoint(0, 1, firstDriver(simulation).position());
        simulation.advance(5_000);
        assertPoint(1, 1, firstDriver(simulation).position());

        RoadPath repeatedVertices = new RoadPath(List.of(CORNER, CORNER, LUNCH.position(), LUNCH.position()));
        assertPoint(1.5, 1, repeatedVertices.positionAt(.5));
        assertEquals(CORNER, new RoadPath(List.of(CORNER, CORNER)).positionAt(.5));
        RoadPath crossing = new RoadPath(List.of(new GeoPoint(0, 179), new GeoPoint(0, -179)));
        assertPoint(0, 180, crossing.positionAt(.5));
    }

    private static void assertPoint(double latitude, double longitude, GeoPoint position) {
        assertEquals(latitude, position.latitude(), 1e-9);
        assertEquals(longitude, position.longitude(), 1e-9);
    }

    private static DispatchSimulation forAssignments(Assignment... assignments) {
        return new DispatchSimulation(new Scenario(id(7), "Lunch shift", DEPOT, List.of(assignments)),
                Preset.INCIDENT_FREE, 0);
    }

    private static Summary cleanSummary(long elapsed, int stops, long drive, long distance, int returns, int drivers) {
        return new Summary(elapsed, stops, stops, drive, stops * 180_000L, distance, returns, drivers,
                elapsed, 0, 0, 0, Map.of(), 0, 0L, Preset.INCIDENT_FREE, "0", Outcome.COMPLETE, null,
                distance, 0, 0, 0, 0, 0, Outcome.COMPLETE, Outcome.COMPLETE, Preset.INCIDENT_FREE.config(), null,
                drive, stops * 180_000L, 0, 0, List.of());
    }

    static void assertSameStateAtNewRevision(Snapshot previous, Snapshot current) {
        assertTrue(current.revision() > previous.revision());
        assertEquals(new Snapshot(previous.status(), previous.elapsedMillis(), previous.speed(), previous.drivers(),
                previous.completedStops(), previous.totalStops(), previous.events(), previous.summary(),
                previous.preset(), previous.seed(), previous.incidents(), previous.activeIncidents(),
                previous.resolvedIncidents(), previous.developmentIncidentsEnabled(), previous.forcedIncident(),
                previous.forcedIncidentDriverId(), current.revision(), previous.deliveries(), previous.recoveryPossible(),
                previous.pendingPreviewId()),
                current);
    }

    private static Driver firstDriver(DispatchSimulation simulation) {
        return simulation.snapshot().drivers().getFirst();
    }

    private static UUID id(long value) {
        return new UUID(0, value);
    }
}
