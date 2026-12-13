package com.routeforge.simulation;

import com.routeforge.domain.routing.DeliveryService;
import com.routeforge.provider.GeoPoint;
import com.routeforge.simulation.IncidentConfig.Preset;
import com.routeforge.simulation.IncidentEngine.DriverSchedule;
import com.routeforge.simulation.IncidentEngine.ScheduledIncident;
import com.routeforge.simulation.IncidentEngine.Type;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** Runs a shift from an immutable route snapshot and explicit clock ticks. */
public final class DispatchSimulation {
    private static final Set<Integer> SPEEDS = Set.of(1, 5, 10, 30, 60);
    private static final long SERVICE_MILLIS = DeliveryService.DURATION.toMillis();

    private final Scenario scenario;
    private final List<DriverRun> drivers;
    private final ShiftTotals totals;
    private final boolean developmentIncidentsEnabled;
    private final PriorityQueue<DriverRun> boundaries = new PriorityQueue<>(Comparator
            .comparingLong((DriverRun driver) -> driver.boundaryMillis).thenComparingInt(driver -> driver.order));
    private final List<Event> events = new ArrayList<>();
    private final List<IncidentRun> incidents = new ArrayList<>();

    private Preset preset;
    private IncidentConfig incidentConfig;
    private Type forcedIncident;
    private long seed;
    private Status status;
    private long elapsedMillis;
    private int speed;
    private int completedStops;

    public DispatchSimulation(Scenario scenario) {
        this(scenario, false);
    }

    public DispatchSimulation(Scenario scenario, boolean developmentIncidentsEnabled) {
        this(scenario, Preset.REALISTIC, ThreadLocalRandom.current().nextLong(), developmentIncidentsEnabled);
    }

    public DispatchSimulation(Scenario scenario, Preset preset, long seed) {
        this(scenario, preset, seed, false);
    }

    private DispatchSimulation(Scenario scenario, Preset preset, long seed, boolean developmentIncidentsEnabled) {
        this(scenario, preset.config(), seed, developmentIncidentsEnabled);
        this.preset = preset;
    }

    /** Allows callers to run a shift with individual rules in place of a preset. */
    public DispatchSimulation(Scenario scenario, IncidentConfig config, long seed) {
        this(scenario, config, seed, false);
    }

    private DispatchSimulation(Scenario scenario, IncidentConfig config, long seed, boolean developmentIncidentsEnabled) {
        this.scenario = Objects.requireNonNull(scenario, "A simulation needs a route snapshot.");
        this.developmentIncidentsEnabled = developmentIncidentsEnabled;
        try {
            List<DriverRun> runs = new ArrayList<>();
            for (Assignment assignment : scenario.assignments()) {
                runs.add(new DriverRun(assignment, runs.size()));
            }
            drivers = List.copyOf(runs);
            totals = ShiftTotals.calculate(drivers);
        } catch (ArithmeticException error) {
            throw new IllegalArgumentException("The saved route estimates are too large to simulate.", error);
        }
        validateDelays(config);
        incidentConfig = config;
        this.seed = seed;
        reset();
    }

    public void configureIncidents(Preset preset, Long seed, Type forcedIncident) {
        requireStatus(Status.READY, "Reset the simulation before changing incident settings.");
        if (forcedIncident != null && !developmentIncidentsEnabled) {
            throw new IllegalArgumentException("Development incident controls are disabled.");
        }
        IncidentConfig config = forcedIncident == null ? preset.config() : IncidentConfig.only(forcedIncident);
        validateDelays(config);
        this.preset = preset;
        incidentConfig = config;
        this.forcedIncident = forcedIncident;
        if (seed != null) {
            this.seed = seed;
        }
    }

    public void newSeed() {
        requireStatus(Status.READY, "Reset the simulation before generating another seed.");
        long replacement;
        do {
            replacement = ThreadLocalRandom.current().nextLong();
        } while (replacement == seed);
        seed = replacement;
    }

    private void validateDelays(IncidentConfig config) {
        Objects.requireNonNull(config, "Incident settings are required.");
        try {
            long fleetDelay = 0;
            for (DriverRun driver : drivers) {
                long eligibleLegs = driver.driveTimes.stream().filter(time -> time > 0).count();
                long delay = config.maximumDelayMillis(eligibleLegs);
                Math.addExact(driver.plannedCompletionMillis, delay);
                fleetDelay = Math.addExact(fleetDelay, delay);
            }
        } catch (ArithmeticException error) {
            throw new IllegalArgumentException("The route estimates and incident durations are too large to simulate.", error);
        }
    }

    public void start() {
        requireStatus(Status.READY, "Reset the simulation before starting another shift.");
        status = Status.RUNNING;
        record(EventType.SHIFT_STARTED, null, null, "Shift started.");
        IncidentEngine engine = new IncidentEngine(seed, incidentConfig);
        for (DriverRun driver : drivers) {
            if (driver.assignment.legs().isEmpty()) {
                driver.finish(0);
                record(EventType.DRIVER_IDLE, driver, null, driver.assignment.name() + " stayed at the depot.");
            } else {
                driver.schedule = engine.schedule(driver.assignment.driverId(), driver.driveTimes);
                if (driver.schedule.sick()) {
                    makeUnavailable(driver, Type.SICK_DRIVER, scenario.depot().position());
                } else {
                    depart(driver);
                }
            }
        }
        advanceTo(0);
    }

    public void pause() {
        requireStatus(Status.RUNNING, "Only a running simulation can be paused.");
        status = Status.PAUSED;
        record(EventType.SHIFT_PAUSED, null, null, "Shift paused.");
    }

    public void resume() {
        requireStatus(Status.PAUSED, "Only a paused simulation can be resumed.");
        status = Status.RUNNING;
        record(EventType.SHIFT_RESUMED, null, null, "Shift resumed.");
    }

    public void reset() {
        status = Status.READY;
        elapsedMillis = 0;
        speed = 1;
        completedStops = 0;
        events.clear();
        incidents.clear();
        boundaries.clear();
        drivers.forEach(DriverRun::reset);
    }

    public void setSpeed(int speed) {
        if (!SPEEDS.contains(speed)) {
            throw new IllegalArgumentException("Choose a simulation speed of 1×, 5×, 10×, 30×, or 60×.");
        }
        if (status == Status.COMPLETED) {
            throw new IllegalStateException("Reset the completed simulation before changing its speed.");
        }
        if (this.speed != speed) {
            this.speed = speed;
            if (status != Status.READY) {
                record(EventType.SPEED_CHANGED, null, null, "Simulation speed set to " + speed + "×.");
            }
        }
    }

    /** Advances by caller-supplied unscaled time. Ready, paused and completed shifts stay frozen. */
    public void advance(long realMillis) {
        if (realMillis < 0) {
            throw new IllegalArgumentException("A simulation tick cannot have a negative duration.");
        }
        if (status == Status.RUNNING) {
            long available = Long.MAX_VALUE - elapsedMillis;
            long target = realMillis > available / speed ? Long.MAX_VALUE : elapsedMillis + realMillis * speed;
            advanceTo(target);
        }
    }

    public Snapshot snapshot() {
        List<Incident> observed = incidents.stream().map(IncidentRun::snapshot).toList();
        int active = (int) observed.stream().filter(incident -> incident.status() == IncidentStatus.ACTIVE).count();
        int resolved = (int) observed.stream().filter(incident -> incident.status() == IncidentStatus.RESOLVED).count();
        List<Driver> fleet = drivers.stream().map(driver -> driver.snapshot(scenario.depot(), elapsedMillis)).toList();
        return new Snapshot(status, elapsedMillis, speed, fleet, completedStops, totals.deliveries(),
                List.copyOf(events), status == Status.COMPLETED ? summarize() : null, preset, Long.toString(seed),
                observed, active, resolved, developmentIncidentsEnabled, forcedIncident);
    }

    private Summary summarize() {
        int returned = 0;
        int unavailable = 0;
        for (DriverRun driver : drivers) {
            if (driver.state == DriverState.UNAVAILABLE) {
                unavailable++;
            } else if (driver.state == DriverState.FINISHED && !driver.deliveries.isEmpty()) {
                returned++;
            }
        }
        Map<Type, Integer> counts = new EnumMap<>(Type.class);
        long delayMillis = 0;
        for (IncidentRun incident : incidents) {
            counts.merge(incident.type, 1, Integer::sum);
            delayMillis += incident.delayMillis;
        }
        boolean complete = unavailable == 0;
        return new Summary(elapsedMillis, completedStops, totals.deliveries(), totals.driveMillis(),
                totals.deliveries() * SERVICE_MILLIS, totals.distanceMeters(), returned, drivers.size(),
                totals.plannedCompletionMillis(), totals.deliveries() - completedStops, unavailable, incidents.size(),
                Map.copyOf(counts), delayMillis, complete ? elapsedMillis - totals.plannedCompletionMillis() : null,
                preset, Long.toString(seed), complete ? Outcome.COMPLETE : Outcome.INCOMPLETE, forcedIncident);
    }

    private void advanceTo(long targetMillis) {
        while (!boundaries.isEmpty() && boundaries.element().boundaryMillis <= targetMillis) {
            DriverRun driver = boundaries.remove();
            elapsedMillis = driver.boundaryMillis;
            reachBoundary(driver);
        }
        if (boundaries.isEmpty()) {
            status = Status.COMPLETED;
            if (drivers.stream().anyMatch(driver -> driver.state == DriverState.UNAVAILABLE)) {
                record(EventType.SHIFT_INCOMPLETE, null, null, "Shift ended with unavailable drivers. "
                        + (totals.deliveries() - completedStops) + " deliveries undelivered.");
            } else {
                record(EventType.SHIFT_COMPLETED, null, null, "Shift completed.");
            }
        } else {
            elapsedMillis = targetMillis;
        }
    }

    private void reachBoundary(DriverRun driver) {
        switch (driver.nextBoundary) {
            case ARRIVAL -> arrive(driver);
            case SERVICE_COMPLETE -> completeService(driver);
            case INCIDENT -> activateIncident(driver);
            case RECOVERY -> recover(driver);
        }
    }

    private void completeService(DriverRun driver) {
        Stop destination = driver.leg().destination();
        completedStops++;
        driver.completed++;
        record(EventType.DELIVERY_COMPLETED, driver, destination,
                driver.assignment.name() + " completed " + destination.name() + ".");
        driver.legIndex++;
        depart(driver);
    }

    private void arrive(DriverRun driver) {
        Stop destination = driver.leg().destination();
        String name = driver.assignment.name();
        if (driver.traffic != null) {
            resolve(driver, driver.traffic, driver.traffic.durationMillis, "ended");
            driver.traffic = null;
        }
        if (driver.returningToDepot()) {
            driver.finish(elapsedMillis);
            record(EventType.DEPOT_RETURN, driver, destination, name + " returned to the depot.");
        } else {
            driver.state = DriverState.SERVICING;
            enqueue(driver, Boundary.SERVICE_COMPLETE, elapsedMillis + SERVICE_MILLIS);
            record(EventType.SERVICE_STARTED, driver, destination,
                    name + " began service at " + destination.name() + ".");
        }
    }

    private void depart(DriverRun driver) {
        Leg leg = driver.leg();
        driver.state = DriverState.EN_ROUTE;
        driver.departedAtMillis = elapsedMillis;
        driver.stoppedMillis = 0;
        driver.movingDurationMillis = leg.driveMillis();
        driver.nextIncident = 0;
        String destination = driver.returningToDepot() ? "the depot" : leg.destination().name();
        record(EventType.LEG_STARTED, driver, leg.destination(),
                driver.assignment.name() + " departed for " + destination + ".");
        scheduleTravelBoundary(driver);
    }

    private void enqueue(DriverRun driver, Boundary boundary, long time) {
        driver.nextBoundary = boundary;
        driver.boundaryMillis = time;
        boundaries.add(driver);
    }

    private void scheduleTravelBoundary(DriverRun driver) {
        long movingStart = driver.departedAtMillis + driver.stoppedMillis;
        List<ScheduledIncident> legIncidents = driver.legIncidents();
        if (driver.nextIncident == legIncidents.size()) {
            enqueue(driver, Boundary.ARRIVAL, movingStart + driver.movingDurationMillis);
        } else {
            long offset = legIncidents.get(driver.nextIncident).drivingOffsetMillis();
            if (driver.traffic != null) {
                // Keep the incident at the same point along the slowed leg, strictly before arrival.
                offset += BigInteger.valueOf(offset).multiply(BigInteger.valueOf(driver.traffic.durationMillis))
                        .divide(BigInteger.valueOf(driver.leg().driveMillis())).longValueExact();
            }
            enqueue(driver, Boundary.INCIDENT, movingStart + offset);
        }
    }

    private void activateIncident(DriverRun driver) {
        ScheduledIncident next = driver.legIncidents().get(driver.nextIncident++);
        if (next.type() == Type.VEHICLE_BREAKDOWN) {
            GeoPoint position = driver.travelPosition(elapsedMillis);
            if (driver.traffic != null) {
                long incurred = driver.movingElapsed(elapsedMillis) - next.drivingOffsetMillis();
                resolve(driver, driver.traffic, incurred, "ended when the driver stopped");
                driver.traffic = null;
            }
            makeUnavailable(driver, next.type(), position);
            return;
        }

        IncidentRun incident = observe(driver, next.type(), next.durationMillis(), driver.leg().destination());
        driver.delayMillis += next.durationMillis();
        if (next.type() == Type.TRAFFIC_CONGESTION) {
            driver.state = DriverState.DELAYED;
            driver.movingDurationMillis += next.durationMillis();
            driver.traffic = incident;
            incident.recoveryAtMillis = driver.departedAtMillis + driver.movingDurationMillis;
            scheduleTravelBoundary(driver);
        } else {
            driver.state = DriverState.IMMOBILIZED;
            driver.hold = incident;
            incident.recoveryAtMillis = elapsedMillis + next.durationMillis();
            if (driver.traffic != null) {
                driver.traffic.recoveryAtMillis += next.durationMillis();
            }
            enqueue(driver, Boundary.RECOVERY, incident.recoveryAtMillis);
        }
    }

    private void recover(DriverRun driver) {
        IncidentRun hold = driver.hold;
        driver.stoppedMillis += hold.durationMillis;
        resolve(driver, hold, hold.durationMillis, "cleared");
        driver.hold = null;
        driver.state = driver.traffic == null ? DriverState.EN_ROUTE : DriverState.DELAYED;
        scheduleTravelBoundary(driver);
    }

    private void makeUnavailable(DriverRun driver, Type type, GeoPoint position) {
        driver.state = DriverState.UNAVAILABLE;
        driver.schedule = null;
        driver.unavailablePosition = position;
        driver.unavailableIncident = type;
        IncidentRun incident = observe(driver, type, 0, type == Type.SICK_DRIVER ? null : driver.leg().destination());
        incident.status = IncidentStatus.REQUIRES_INTERVENTION;
    }

    private IncidentRun observe(DriverRun driver, Type type, long durationMillis, Stop destination) {
        IncidentRun incident = new IncidentRun(incidents.size() + 1, type, driver.assignment.driverId(),
                elapsedMillis, durationMillis);
        incidents.add(incident);
        String name = driver.assignment.name();
        String message = switch (type) {
            case TRAFFIC_CONGESTION -> name + " slowed down in traffic.";
            case ROAD_CLOSURE -> name + " stopped at a road obstruction.";
            case FLAT_TIRE -> name + " stopped with a flat tire.";
            case SICK_DRIVER -> name + " called in sick before departure.";
            case VEHICLE_BREAKDOWN -> name + " stopped with a vehicle breakdown and is unavailable.";
        };
        record(EventType.INCIDENT_OCCURRED, driver, destination, message);
        return incident;
    }

    private void resolve(DriverRun driver, IncidentRun incident, long delayMillis, String action) {
        incident.status = IncidentStatus.RESOLVED;
        incident.recoveryAtMillis = null;
        incident.delayMillis = delayMillis;
        String label = switch (incident.type) {
            case TRAFFIC_CONGESTION -> "Traffic delay";
            case ROAD_CLOSURE -> "Road obstruction";
            case FLAT_TIRE -> "Flat tire";
            default -> throw new IllegalStateException("Only temporary incidents can resolve autonomously.");
        };
        record(EventType.INCIDENT_RESOLVED, driver, driver.leg().destination(),
                label + " " + action + " for " + driver.assignment.name() + ".");
    }

    private void record(EventType type, DriverRun driver, Stop destination, String message) {
        events.add(new Event(elapsedMillis, type, driver == null ? null : driver.assignment.driverId(),
                destination == null ? null : destination.id(), message));
    }

    private void requireStatus(Status expected, String message) {
        if (status != expected) {
            throw new IllegalStateException(message);
        }
    }

    public enum Status { READY, RUNNING, PAUSED, COMPLETED }

    public enum DriverState { READY, EN_ROUTE, DELAYED, IMMOBILIZED, SERVICING, FINISHED, UNAVAILABLE }

    public enum IncidentStatus { ACTIVE, RESOLVED, REQUIRES_INTERVENTION }

    public enum Outcome { COMPLETE, INCOMPLETE }

    private enum Boundary { ARRIVAL, SERVICE_COMPLETE, INCIDENT, RECOVERY }

    public enum EventType {
        SHIFT_STARTED, LEG_STARTED, DRIVER_IDLE, SERVICE_STARTED, DELIVERY_COMPLETED, DEPOT_RETURN,
        SHIFT_PAUSED, SHIFT_RESUMED, SPEED_CHANGED, INCIDENT_OCCURRED, INCIDENT_RESOLVED,
        SHIFT_COMPLETED, SHIFT_INCOMPLETE
    }

    public record Scenario(UUID planId, String planName, Stop depot, List<Assignment> assignments) {
        public Scenario {
            Objects.requireNonNull(planId, "A simulation needs a saved plan ID.");
            Objects.requireNonNull(planName, "A simulation needs a plan name.");
            Objects.requireNonNull(depot, "A simulation needs a depot.");
            assignments = List.copyOf(assignments);
            if (assignments.isEmpty()) {
                throw new IllegalArgumentException("A simulation needs at least one driver.");
            }
            Set<UUID> driverIds = new HashSet<>();
            Set<UUID> stopIds = new HashSet<>();
            stopIds.add(depot.id());
            for (Assignment assignment : assignments) {
                if (!driverIds.add(assignment.driverId())) {
                    throw new IllegalArgumentException("A driver cannot have more than one simulation route.");
                }
                List<Leg> legs = assignment.legs();
                if (legs.isEmpty()) {
                    continue;
                }
                if (legs.size() < 2 || !legs.getLast().destination().equals(depot)) {
                    throw new IllegalArgumentException("Every delivery route must end at the depot.");
                }
                for (Leg leg : legs.subList(0, legs.size() - 1)) {
                    if (!stopIds.add(leg.destination().id())) {
                        throw new IllegalArgumentException("Each simulated delivery must be assigned exactly once.");
                    }
                }
            }
        }
    }

    public record Stop(UUID id, String name, GeoPoint position) {
        public Stop {
            Objects.requireNonNull(id, "A simulation location needs an ID.");
            Objects.requireNonNull(name, "A simulation location needs a name.");
            Objects.requireNonNull(position, "A simulation location needs coordinates.");
        }
    }

    public record Assignment(UUID driverId, String name, List<Leg> legs) {
        public Assignment {
            Objects.requireNonNull(driverId, "An assignment needs a driver ID.");
            Objects.requireNonNull(name, "An assignment needs a driver name.");
            legs = List.copyOf(legs);
        }
    }

    public record Leg(Stop destination, long driveMillis, long distanceMeters, List<GeoPoint> coordinates) {
        public Leg {
            Objects.requireNonNull(destination, "A route leg needs a destination.");
            coordinates = List.copyOf(coordinates);
            if (driveMillis < 0 || distanceMeters < 0) {
                throw new IllegalArgumentException("Route leg estimates must be nonnegative.");
            }
            if (coordinates.size() < 2) {
                throw new IllegalArgumentException("Every route leg needs road geometry.");
            }
        }
    }

    public record Snapshot(Status status, long elapsedMillis, int speed, List<Driver> drivers,
                           int completedStops, int totalStops, List<Event> events, Summary summary,
                           Preset preset, String seed, List<Incident> incidents, int activeIncidents,
                           int resolvedIncidents, boolean developmentIncidentsEnabled, Type forcedIncident) {}

    public record Driver(UUID driverId, String name, DriverState state, GeoPoint position, Stop destination,
                         List<UUID> remainingStopIds, List<UUID> completedStopIds, Long estimatedCompletionMillis,
                         Long finishedAtMillis, Type activeIncidentType) {}

    public record Event(long elapsedMillis, EventType type, UUID driverId, UUID stopId, String message) {}

    public record Incident(int id, Type type, UUID driverId, long occurredAtMillis, IncidentStatus status,
                           Long recoveryAtMillis) {}

    public record Summary(long elapsedMillis, int completedStops, int totalStops, long totalDriveMillis,
                          long totalServiceMillis, long totalDistanceMeters, int driversReturned, int driverCount,
                          long plannedCompletionMillis, int undeliveredStops, int unavailableDrivers, int incidentCount,
                          Map<Type, Integer> incidentsByType, long incidentDelayMillis, Long completionDifferenceMillis,
                          Preset preset, String seed, Outcome outcome, Type forcedIncident) {}

    private static final class IncidentRun {
        private final int id;
        private final Type type;
        private final UUID driverId;
        private final long occurredAtMillis;
        private final long durationMillis;
        private IncidentStatus status = IncidentStatus.ACTIVE;
        private Long recoveryAtMillis;
        private long delayMillis;

        private IncidentRun(int id, Type type, UUID driverId, long occurredAtMillis, long durationMillis) {
            this.id = id;
            this.type = type;
            this.driverId = driverId;
            this.occurredAtMillis = occurredAtMillis;
            this.durationMillis = durationMillis;
        }

        private Incident snapshot() {
            return new Incident(id, type, driverId, occurredAtMillis, status, recoveryAtMillis);
        }
    }

    private static final class DriverRun {
        private final Assignment assignment;
        private final int order;
        private final List<UUID> deliveries;
        private final List<RoadPath> paths;
        private final List<Long> driveTimes;
        private final long plannedCompletionMillis;

        private DriverState state;
        private DriverSchedule schedule;
        private int legIndex;
        private int completed;
        private int nextIncident;
        private long departedAtMillis;
        private long stoppedMillis;
        private long movingDurationMillis;
        private long delayMillis;
        private long boundaryMillis;
        private Boundary nextBoundary;
        private Long finishedAtMillis;
        private IncidentRun hold;
        private IncidentRun traffic;
        private Type unavailableIncident;
        private GeoPoint unavailablePosition;

        private DriverRun(Assignment assignment, int order) {
            this.assignment = assignment;
            this.order = order;
            List<Leg> legs = assignment.legs();
            deliveries = legs.subList(0, Math.max(0, legs.size() - 1)).stream()
                    .map(leg -> leg.destination().id()).toList();
            paths = legs.stream().map(leg -> new RoadPath(leg.coordinates())).toList();
            driveTimes = legs.stream().map(Leg::driveMillis).toList();
            long driveMillis = legs.stream().mapToLong(Leg::driveMillis).reduce(0, Math::addExact);
            plannedCompletionMillis = Math.addExact(driveMillis, deliveries.size() * SERVICE_MILLIS);
        }

        private void reset() {
            state = DriverState.READY;
            schedule = null;
            legIndex = 0;
            completed = 0;
            delayMillis = 0;
            finishedAtMillis = null;
            hold = null;
            traffic = null;
            unavailableIncident = null;
            unavailablePosition = null;
        }

        private void finish(long elapsedMillis) {
            state = DriverState.FINISHED;
            schedule = null;
            finishedAtMillis = elapsedMillis;
        }

        private Leg leg() {
            return assignment.legs().get(legIndex);
        }

        private boolean returningToDepot() {
            return legIndex == deliveries.size();
        }

        private List<ScheduledIncident> legIncidents() {
            return schedule.legs().get(legIndex);
        }

        private long movingElapsed(long elapsedMillis) {
            long movingThrough = hold == null ? elapsedMillis : hold.occurredAtMillis;
            return movingThrough - departedAtMillis - stoppedMillis;
        }

        private GeoPoint travelPosition(long elapsedMillis) {
            double fraction = movingDurationMillis == 0 ? 1
                    : (double) movingElapsed(elapsedMillis) / movingDurationMillis;
            return paths.get(legIndex).positionAt(fraction);
        }

        private Driver snapshot(Stop depot, long elapsedMillis) {
            Stop destination = state == DriverState.FINISHED || unavailableIncident == Type.SICK_DRIVER
                    || paths.isEmpty() ? null : leg().destination();
            GeoPoint position = switch (state) {
                case READY -> depot.position();
                case EN_ROUTE, DELAYED, IMMOBILIZED -> travelPosition(elapsedMillis);
                case SERVICING -> paths.get(legIndex).positionAt(1);
                case FINISHED -> paths.isEmpty() ? depot.position() : paths.getLast().positionAt(1);
                case UNAVAILABLE -> unavailablePosition;
            };
            Type active = switch (state) {
                case IMMOBILIZED -> hold.type;
                case DELAYED -> traffic.type;
                case UNAVAILABLE -> unavailableIncident;
                default -> null;
            };
            return new Driver(assignment.driverId(), assignment.name(), state, position, destination,
                    deliveries.subList(completed, deliveries.size()), deliveries.subList(0, completed),
                    state == DriverState.UNAVAILABLE ? null : plannedCompletionMillis + delayMillis, finishedAtMillis,
                    active);
        }
    }

    private record ShiftTotals(int deliveries, long driveMillis, long distanceMeters, long plannedCompletionMillis) {
        private static ShiftTotals calculate(List<DriverRun> drivers) {
            int deliveries = 0;
            long driveMillis = 0;
            long distanceMeters = 0;
            long plannedCompletionMillis = 0;
            for (DriverRun driver : drivers) {
                deliveries = Math.addExact(deliveries, driver.deliveries.size());
                plannedCompletionMillis = Math.max(plannedCompletionMillis, driver.plannedCompletionMillis);
                for (Leg leg : driver.assignment.legs()) {
                    driveMillis = Math.addExact(driveMillis, leg.driveMillis());
                    distanceMeters = Math.addExact(distanceMeters, leg.distanceMeters());
                }
            }
            return new ShiftTotals(deliveries, driveMillis, distanceMeters, plannedCompletionMillis);
        }
    }
}
