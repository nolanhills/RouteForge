package com.routeforge.simulation;

import com.routeforge.domain.routing.DeliveryService;
import com.routeforge.domain.routing.TravelCost;
import com.routeforge.optimization.DynamicOptimizer;
import com.routeforge.optimization.DynamicOptimizer.Mode;
import com.routeforge.provider.GeoPoint;
import com.routeforge.simulation.DispatchOptimization.DriverComparison;
import com.routeforge.simulation.DispatchOptimization.DriverGeometry;
import com.routeforge.simulation.DispatchOptimization.GeometryRequest;
import com.routeforge.simulation.DispatchOptimization.Metrics;
import com.routeforge.simulation.DispatchOptimization.Work;
import com.routeforge.simulation.IncidentConfig.Preset;
import com.routeforge.simulation.IncidentEngine.DriverSchedule;
import com.routeforge.simulation.IncidentEngine.ScheduledIncident;
import com.routeforge.simulation.IncidentEngine.Type;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
    private final RouteResolver routing;
    private final boolean developmentIncidentsEnabled;
    private final PriorityQueue<DriverRun> boundaries = new PriorityQueue<>(Comparator
            .comparingLong((DriverRun driver) -> driver.boundaryMillis).thenComparingInt(driver -> driver.order));
    private final List<Event> events = new ArrayList<>();
    private final List<IncidentRun> incidents = new ArrayList<>();
    private final Map<UUID, DeliveryRun> deliveries = new LinkedHashMap<>();
    private final Map<EventType, Integer> eventCounts = new EnumMap<>(EventType.class);
    private final Set<UUID> reassigned = new HashSet<>();
    private final Set<UUID> recoveredByOptimization = new HashSet<>();
    private final List<DispatchOptimization.Approval> optimizations = new ArrayList<>();

    private Preset preset;
    private IncidentConfig incidentConfig;
    private Type forcedIncident;
    private UUID forcedIncidentDriverId;
    private long seed;
    private Status status;
    private long elapsedMillis;
    private int speed;
    private int completedStops;
    private long revision;
    private int interventionCount;
    private int reassignmentOperations;
    private PreparedPreview preparedPreview;
    private UUID optimizationRequestId;

    public DispatchSimulation(Scenario scenario) {
        this(scenario, false);
    }

    public DispatchSimulation(Scenario scenario, boolean developmentIncidentsEnabled) {
        this(scenario, developmentIncidentsEnabled, null);
    }

    public DispatchSimulation(Scenario scenario, boolean developmentIncidentsEnabled, RouteResolver routing) {
        this(scenario, Preset.REALISTIC.config(), ThreadLocalRandom.current().nextLong(),
                developmentIncidentsEnabled, routing);
        preset = Preset.REALISTIC;
    }

    public DispatchSimulation(Scenario scenario, Preset preset, long seed) {
        this(scenario, preset, seed, false);
    }

    private DispatchSimulation(Scenario scenario, Preset preset, long seed, boolean developmentIncidentsEnabled) {
        this(scenario, preset.config(), seed, developmentIncidentsEnabled, null);
        this.preset = preset;
    }

    /** Allows callers to run a shift with individual rules in place of a preset. */
    public DispatchSimulation(Scenario scenario, IncidentConfig config, long seed) {
        this(scenario, config, seed, null);
    }

    public DispatchSimulation(Scenario scenario, IncidentConfig config, long seed, RouteResolver routing) {
        this(scenario, config, seed, false, routing);
    }

    private DispatchSimulation(Scenario scenario, IncidentConfig config, long seed,
                               boolean developmentIncidentsEnabled, RouteResolver routing) {
        this.scenario = Objects.requireNonNull(scenario, "A simulation needs a route snapshot.");
        this.developmentIncidentsEnabled = developmentIncidentsEnabled;
        this.routing = routing;
        try {
            List<DriverRun> runs = new ArrayList<>();
            for (Assignment assignment : scenario.assignments()) {
                runs.add(new DriverRun(assignment, scenario.depot(), runs.size()));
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
        configureIncidents(preset, seed, forcedIncident, null);
    }

    public void configureIncidents(Preset preset, Long seed, Type forcedIncident, UUID forcedIncidentDriverId) {
        requireStatus(Status.READY, "Reset the simulation before changing incident settings.");
        if (forcedIncident != null && !developmentIncidentsEnabled) {
            throw new IllegalArgumentException("Development incident controls are disabled.");
        }
        if (forcedIncidentDriverId != null) {
            if (forcedIncident == null) {
                throw new IllegalArgumentException("Choose an incident type before selecting a driver to force.");
            }
            findDriver(forcedIncidentDriverId);
        }
        IncidentConfig config = forcedIncident == null || forcedIncidentDriverId != null
                ? preset.config() : IncidentConfig.only(forcedIncident);
        validateDelays(config);
        if (forcedIncidentDriverId != null) validateDelays(IncidentConfig.only(forcedIncident));
        this.preset = preset;
        incidentConfig = config;
        this.forcedIncident = forcedIncident;
        this.forcedIncidentDriverId = forcedIncidentDriverId;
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
        changeRevision();
        for (DriverRun driver : drivers) {
            if (driver.route.isEmpty()) {
                driver.finish(0, scenario.depot().position(), false);
                record(EventType.DRIVER_IDLE, driver, null, driver.assignment.name() + " stayed at the depot.");
            } else {
                DriverSchedule schedule = incidentEngine(driver).schedule(driver.id(), driver.driveTimes);
                driver.installSchedule(schedule);
                if (schedule.sick()) {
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
        changeRevision();
        record(EventType.SHIFT_PAUSED, null, null, "Shift paused.");
    }

    public void resume() {
        requireStatus(Status.PAUSED, "Only a paused simulation can be resumed.");
        status = Status.RUNNING;
        changeRevision();
        record(EventType.SHIFT_RESUMED, null, null, "Shift resumed.");
        advanceTo(elapsedMillis);
    }

    public void reset() {
        status = Status.READY;
        elapsedMillis = 0;
        speed = 1;
        completedStops = 0;
        events.clear();
        eventCounts.clear();
        incidents.clear();
        boundaries.clear();
        drivers.forEach(DriverRun::reset);
        deliveries.clear();
        for (DriverRun driver : drivers) {
            for (Stop stop : driver.outstanding) deliveries.put(stop.id(), new DeliveryRun(stop, driver));
        }
        reassigned.clear();
        recoveredByOptimization.clear();
        optimizations.clear();
        interventionCount = 0;
        reassignmentOperations = 0;
        changeRevision();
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
        List<Driver> fleet = drivers.stream().map(this::snapshot).toList();
        return new Snapshot(status, elapsedMillis, speed, fleet, completedStops, totals.deliveries(),
                List.copyOf(events), status == Status.COMPLETED ? summarize() : null, preset, Long.toString(seed),
                observed, active, resolved, developmentIncidentsEnabled, forcedIncident, forcedIncidentDriverId,
                revision, deliveries.values().stream().map(DeliveryRun::snapshot).toList(), recoveryPossible(),
                preparedPreview == null || preparedPreview.optimization() == null ? null : preparedPreview.id());
    }

    public Preview preview(PreviewRequest request) {
        if (request == null || request.revision() == null || request.action() == null) {
            throw new IllegalArgumentException("Choose an intervention and supply its operational revision.");
        }
        requireIntervention(request.revision());
        DriverRun source = request.sourceDriverId() == null ? null : findDriver(request.sourceDriverId());
        DriverRun receiver = request.receivingDriverId() == null ? null : findDriver(request.receivingDriverId());
        Action action = request.action();
        boolean reassign = action == Action.REASSIGN || action == Action.REASSIGN_ALL;
        if (reassign != (receiver != null) || (!reassign && source == null)
                || (source != null && source == receiver)) {
            throw new IllegalArgumentException("Choose compatible source and receiving assignments.");
        }
        if (receiver != null && !receiver.eligible()) {
            throw new IllegalArgumentException("The receiving driver is unavailable or removed from service.");
        }
        boolean remove = action == Action.REMOVE_DRIVER;
        if (remove && (!source.eligible() || source.state == DriverState.SERVICING)) {
            throw new IllegalArgumentException("The driver must be available and finish any active service before removal.");
        }
        List<Stop> selected = selectDeliveries(request, source, remove);
        Set<Stop> selection = Set.copyOf(selected);
        List<DriverChange> changes = new ArrayList<>(2);
        try {
            if (source != null) {
                changes.add(planRoute(source, source.outstanding.stream().filter(stop -> !selection.contains(stop))
                        .toList(), remove));
            }
            if (receiver != null) {
                List<Stop> stops = new ArrayList<>(receiver.outstanding);
                stops.addAll(selected);
                changes.add(planRoute(receiver, List.copyOf(stops), false));
            }
        } catch (ArithmeticException error) {
            throw new IllegalArgumentException("The revised routes exceed the simulation's supported estimates.", error);
        }
        List<String> warnings = new ArrayList<>();
        warnings.add("Estimates include known delays. Future incidents can change the observed finish.");
        if (remove) warnings.add("The driver will leave active service without a depot return. Any outstanding deliveries will join the unassigned queue.");
        if (action == Action.UNASSIGN) warnings.add("Unassigned deliveries remain unfinished until a driver is assigned.");
        if (source != null && source.state == DriverState.UNAVAILABLE) {
            warnings.add("The source driver remains permanently unavailable.");
        }
        if (!remove && changes.stream().anyMatch(change -> change.driver().hold != null || change.driver().traffic != null)) {
            warnings.add("Current disruptions remain in effect, including simulated road obstructions.");
        }
        Long fleetFinish = projectedFleetFinish(changes, source, receiver, selected.size());
        if (fleetFinish == null) warnings.add("Some remaining deliveries will have no available driver.");
        List<DriverImpact> impacts = changes.stream().map(this::impact).toList();
        Preview preview = new Preview(UUID.randomUUID(), revision, action, request.sourceDriverId(),
                request.receivingDriverId(), selected, impacts, fleetFinish, List.copyOf(warnings));
        expirePreview();
        preparedPreview = new PreparedPreview(preview.id(), preview, null, List.copyOf(changes));
        return preview;
    }

    public void confirm(UUID previewId, long expectedRevision) {
        PreparedPreview prepared = requirePreview(previewId, expectedRevision);
        if (prepared.optimization() != null) {
            applyOptimization(prepared);
        } else {
            applyIntervention(prepared);
        }
        changeRevision();
        if (status == Status.INTERVENTION_REQUIRED && !boundaries.isEmpty()) {
            status = Status.PAUSED;
            record(EventType.SHIFT_RECOVERED, null, null, "Work was assigned to an available driver. Resume to continue the shift.");
        } else if (status == Status.PAUSED && boundaries.isEmpty() && completedStops < totals.deliveries()) {
            requireRecovery();
        }
    }

    private void applyIntervention(PreparedPreview prepared) {
        Preview preview = prepared.intervention();
        DriverRun receiver = preview.receivingDriverId() == null ? null : findDriver(preview.receivingDriverId());
        DriverRun source = preview.sourceDriverId() == null ? null : findDriver(preview.sourceDriverId());
        for (Stop stop : preview.deliveries()) {
            DeliveryRun delivery = deliveries.get(stop.id());
            delivery.owner = receiver;
            delivery.state = receiver == null ? DeliveryState.UNASSIGNED : DeliveryState.ASSIGNED;
            if (receiver == null) {
                record(EventType.DELIVERY_UNASSIGNED, source, stop, stop.name() + " moved to the unassigned queue.");
            } else {
                reassigned.add(stop.id());
                String previousOwner = source == null ? "the unassigned queue" : source.assignment.name();
                record(EventType.DELIVERY_REASSIGNED, receiver, stop,
                        stop.name() + " transferred from " + previousOwner + " to " + receiver.assignment.name() + ".");
            }
        }
        for (DriverChange change : prepared.changes()) install(change);
        if (receiver != null) reassignmentOperations++;
        interventionCount++;
    }

    public Work beginOptimization(Mode mode, long expectedRevision) {
        Objects.requireNonNull(mode, "Choose an optimization mode.");
        requireIntervention(expectedRevision);
        expirePreview();
        UUID depotId = scenario.depot().id();
        Map<UUID, GeoPoint> destinations = new LinkedHashMap<>();
        destinations.put(depotId, scenario.depot().position());
        List<UUID> outstanding = new ArrayList<>();
        boolean stranded = false;
        for (DeliveryRun delivery : deliveries.values()) {
            if (delivery.state == DeliveryState.COMPLETED) continue;
            outstanding.add(delivery.stop.id());
            destinations.put(delivery.stop.id(), delivery.stop.position());
            stranded |= delivery.owner == null || !delivery.owner.eligible();
        }
        Map<UUID, GeoPoint> origins = new LinkedHashMap<>(destinations);
        Map<DynamicOptimizer.Edge, TravelCost> known = new HashMap<>();
        List<DynamicOptimizer.Driver> fleet = new ArrayList<>();
        int commitments = 0;
        for (DriverRun driver : drivers) {
            UUID start = null;
            UUID commitment = null;
            long remainingService = 0;
            long delay = 0;
            if (driver.eligible()) {
                start = depotId;
                if (driver.state == DriverState.SERVICING) {
                    commitment = driver.leg().destination().id();
                    start = driver.position(elapsedMillis).equals(destinations.get(commitment))
                            ? commitment : positionNode(origins, driver);
                    remainingService = driver.boundaryMillis - elapsedMillis;
                    commitments++;
                } else if (driver.traveling()) {
                    start = positionNode(origins, driver);
                    var remaining = new TravelCost(Duration.ofMillis(driver.leg().driveMillis() - nominalProgress(driver)),
                            Math.round(driver.leg().distanceMeters() * (1 - driver.travelFraction(elapsedMillis))));
                    known.put(new DynamicOptimizer.Edge(start, driver.leg().destination().id()), remaining);
                    delay = remainingTraffic(driver);
                    if (driver.hold != null) delay += driver.hold.recoveryAtMillis - elapsedMillis;
                } else if (!driver.position(elapsedMillis).equals(scenario.depot().position())) {
                    start = positionNode(origins, driver);
                    known.put(new DynamicOptimizer.Edge(start, depotId), new TravelCost(Duration.ZERO, 0));
                }
                for (int index = driver.legIndex + 1; index < driver.route.size(); index++) {
                    UUID originId = driver.route.get(index - 1).leg().destination().id();
                    Leg leg = driver.route.get(index).leg();
                    known.putIfAbsent(new DynamicOptimizer.Edge(originId, leg.destination().id()), costOf(leg));
                    if (commitment != null && index == driver.legIndex + 1) {
                        known.put(new DynamicOptimizer.Edge(start, leg.destination().id()), costOf(leg));
                    }
                }
            }
            fleet.add(new DynamicOptimizer.Driver(driver.id(), start, driver.eligible(), delay, commitment,
                    remainingService, driver.outstanding.stream().map(Stop::id).toList()));
        }
        UUID id = UUID.randomUUID();
        optimizationRequestId = id;
        boolean noCandidateWork = !recoveryPossible() || outstanding.size() == commitments
                || (mode == Mode.RECOVER_OUTSTANDING && !stranded);
        return new Work(id, mode, depotId, elapsedMillis, revision, completedStops, origins, destinations,
                outstanding, fleet, known, noCandidateWork);
    }

    private UUID positionNode(Map<UUID, GeoPoint> origins, DriverRun driver) {
        UUID id = driver.id();
        while (origins.containsKey(id) || deliveries.containsKey(id)) {
            id = UUID.nameUUIDFromBytes(("driver-position/" + id).getBytes(StandardCharsets.UTF_8));
        }
        origins.put(id, driver.position(elapsedMillis));
        return id;
    }

    private static TravelCost costOf(Leg leg) {
        return new TravelCost(Duration.ofMillis(leg.driveMillis()), leg.distanceMeters());
    }

    private void requireOptimization(Work work) {
        requireIntervention(work.revision());
        if (!work.id().equals(optimizationRequestId)) {
            throw new IllegalStateException("The optimization request expired or was superseded. Request a new preview.");
        }
    }

    public List<GeometryRequest> optimizationGeometry(Work work, DynamicOptimizer.Result result,
                                                      Map<DynamicOptimizer.Edge, TravelCost> costs) {
        requireOptimization(work);
        if (!result.improved()) return List.of();
        Map<Edge, Leg> reusable = new HashMap<>();
        for (DriverRun driver : drivers) {
            for (int index = driver.legIndex; index < driver.route.size(); index++) {
                TravelLeg segment = driver.route.get(index);
                reusable.putIfAbsent(segment.edge(), segment.leg());
            }
        }
        List<GeometryRequest> requests = new ArrayList<>();
        Map<UUID, DynamicOptimizer.Driver> inputs = new HashMap<>();
        work.drivers().forEach(driver -> inputs.put(driver.driverId(), driver));
        for (var route : result.proposed().drivers()) {
            DriverRun driver = findDriver(route.driverId());
            if (!driver.eligible() || inputs.get(driver.id()).assignedStopIds().equals(route.stopIds())) continue;
            List<Stop> destinations = new ArrayList<>(route.stopIds().stream().map(id -> deliveries.get(id).stop).toList());
            destinations.add(scenario.depot());
            UUID originId = inputs.get(driver.id()).startLocationId();
            GeoPoint origin = driver.position(elapsedMillis);
            boolean continuesGeometry = false;
            for (int index = 0; index < destinations.size(); index++) {
                Stop destination = destinations.get(index);
                boolean keepCurrent = index == 0 && !driver.route.isEmpty() && destination.equals(driver.leg().destination());
                if (!keepCurrent) {
                    var cost = costs.get(new DynamicOptimizer.Edge(originId, destination.id()));
                    if (cost == null && originId.equals(destination.id())) cost = new TravelCost(Duration.ZERO, 0);
                    if (cost == null) throw new IllegalStateException("The recommended route is missing a road cost.");
                    Edge edge = new Edge(origin, destination.id());
                    Leg existing = reusable.get(edge);
                    if (existing != null && !cost.equals(costOf(existing))) existing = null;
                    requests.add(new GeometryRequest(driver.id(), origin, continuesGeometry, destination, cost, existing));
                    continuesGeometry = true;
                    origin = destination.position();
                } else {
                    origin = driver.segment().end();
                }
                if (!(keepCurrent && driver.state == DriverState.SERVICING)) originId = destination.id();
            }
        }
        return List.copyOf(requests);
    }

    public DispatchOptimization.Preview publishOptimization(Work work, DynamicOptimizer.Result result, List<DriverGeometry> geometry) {
        requireOptimization(work);
        Map<UUID, Map<Edge, Leg>> resolved = new HashMap<>();
        for (DriverGeometry path : geometry) {
            Leg leg = path.leg();
            resolved.computeIfAbsent(path.driverId(), ignored -> new HashMap<>())
                    .put(new Edge(leg.coordinates().getFirst(), leg.destination().id()), leg);
        }
        Map<UUID, DynamicOptimizer.DriverProjection> before = new HashMap<>();
        result.baseline().drivers().forEach(route -> before.put(route.driverId(), route));
        List<DriverComparison> comparisons = new ArrayList<>();
        List<DriverChange> changes = new ArrayList<>();
        List<UUID> transfers = new ArrayList<>();
        try {
            for (var proposed : result.proposed().drivers()) {
                DriverRun driver = findDriver(proposed.driverId());
                var current = before.get(driver.id());
                boolean affected = !current.stopIds().equals(proposed.stopIds());
                DriverChange change = null;
                if (affected) {
                    var stops = proposed.stopIds().stream().map(id -> deliveries.get(id).stop).toList();
                    Map<Edge, Leg> selectedLegs = resolved.getOrDefault(driver.id(), Map.of());
                    RouteResolver selected = (origin, stop) -> selectedLegs.get(new Edge(origin, stop.id()));
                    change = planRoute(driver, stops, false, selected);
                    if (!Objects.equals(proposed.completionMillis(), change.estimate().completionMillis())
                            || proposed.remainingDriveMillis() != change.estimate().driveMillis()
                            || proposed.remainingDistanceMeters() != change.estimate().distanceMeters()) {
                        throw new IllegalStateException("The recommended routes no longer match the validated road costs.");
                    }
                    changes.add(change);
                    for (Stop stop : stops) {
                        if (deliveries.get(stop.id()).owner != driver) transfers.add(stop.id());
                    }
                }
                Long currentEta = driver.state == DriverState.FINISHED ? driver.finishedAtMillis : current.completionMillis();
                comparisons.add(new DriverComparison(driver.id(), driver.assignment.name(), current.stopIds(),
                        proposed.stopIds(), currentEta, affected ? proposed.completionMillis() : currentEta, affected,
                        change == null ? List.of() : previewGeometry(change)));
            }
        } catch (ArithmeticException error) {
            throw new IllegalArgumentException("The revised routes exceed the simulation's supported estimates.", error);
        }
        List<UUID> recovered = result.baseline().uncoveredDeliveryIds().stream()
                .filter(id -> !result.proposed().uncoveredDeliveryIds().contains(id)).toList();
        List<String> warnings = new ArrayList<>();
        warnings.add("Projections include known delays. Future disruptions can change the outcome.");
        if (!result.proposed().uncoveredDeliveryIds().isEmpty()) {
            warnings.add("Some outstanding deliveries have no serviceable route in this recommendation.");
        }
        if (!recoveryPossible()) warnings.add("No eligible drivers remain in service.");
        if (result.limitReached()) warnings.add("The search reached its iteration limit.");
        if (!result.improved()) warnings.add("No improvement was found for this mode.");
        UUID previewId = result.improved() ? work.id() : null;
        var preview = new DispatchOptimization.Preview(previewId, revision, work.mode(), Metrics.from(result.baseline()),
                Metrics.from(result.proposed()), List.copyOf(comparisons), recovered, List.copyOf(transfers), List.copyOf(warnings));
        optimizationRequestId = null;
        if (previewId != null) preparedPreview = new PreparedPreview(previewId, null, preview, List.copyOf(changes));
        return preview;
    }

    private List<List<GeoPoint>> previewGeometry(DriverChange change) {
        List<List<GeoPoint>> geometry = new ArrayList<>();
        for (int index = 0; index < change.route().size(); index++) {
            TravelLeg leg = change.route().get(index);
            if (index == 0 && change.keepCurrent()) {
                if (change.driver().traveling()) {
                    List<GeoPoint> remaining = leg.path().remaining(change.driver().travelFraction(elapsedMillis));
                    if (!remaining.isEmpty()) geometry.add(remaining);
                }
            } else {
                geometry.add(leg.leg().coordinates());
            }
        }
        return List.copyOf(geometry);
    }

    private void applyOptimization(PreparedPreview prepared) {
        for (DriverChange change : prepared.changes()) {
            DriverRun driver = change.driver();
            for (Stop stop : change.stops()) {
                DeliveryRun delivery = deliveries.get(stop.id());
                if (delivery.owner != driver) {
                    DriverRun previous = delivery.owner;
                    delivery.owner = driver;
                    delivery.state = DeliveryState.ASSIGNED;
                    reassigned.add(stop.id());
                    String source = previous == null ? "the unassigned queue" : previous.assignment.name();
                    record(EventType.DELIVERY_REASSIGNED, driver, stop,
                            stop.name() + " transferred from " + source + " to " + driver.assignment.name() + ".");
                }
            }
        }
        for (DriverChange change : prepared.changes()) {
            DriverRun driver = change.driver();
            if (driver.traveling() && !change.keepCurrent() && !driver.returningToDepot()) {
                DeliveryRun formerDestination = deliveries.get(driver.leg().destination().id());
                if (formerDestination.owner == driver) formerDestination.state = DeliveryState.ASSIGNED;
            }
        }
        prepared.changes().forEach(this::install);
        var approval = DispatchOptimization.Approval.from(prepared.optimization(), elapsedMillis);
        optimizations.add(approval);
        recoveredByOptimization.addAll(approval.recoveredDeliveryIds());
        record(EventType.OPTIMIZATION_APPROVED, null, null, "Dispatcher approved route optimization.", approval);
    }

    public void cancel(UUID previewId, long expectedRevision) {
        requirePreview(previewId, expectedRevision);
        expirePreview();
    }

    public void acknowledge(int incidentId, long expectedRevision) {
        requireIntervention(expectedRevision);
        if (incidentId < 1 || incidentId > incidents.size()) {
            throw new IllegalArgumentException("Choose an incident from this shift.");
        }
        IncidentRun incident = incidents.get(incidentId - 1);
        if (incident.acknowledgedAtMillis != null) {
            throw new IllegalStateException("That incident has already been acknowledged.");
        }
        incident.acknowledgedAtMillis = elapsedMillis;
        DriverRun driver = findDriver(incident.driverId);
        record(EventType.INCIDENT_ACKNOWLEDGED, driver, incident.destination,
                "Dispatcher acknowledged incident #" + incidentId + " for " + driver.assignment.name() + ".");
        interventionCount++;
        changeRevision();
    }

    public void terminate(long expectedRevision) {
        requireIntervention(expectedRevision);
        status = Status.COMPLETED;
        boundaries.clear();
        interventionCount++;
        changeRevision();
        record(EventType.SHIFT_TERMINATED, null, null, "Dispatcher ended the shift with "
                + (totals.deliveries() - completedStops) + " outstanding deliveries.");
    }

    private void requireIntervention(long expectedRevision) {
        if (status != Status.PAUSED && status != Status.INTERVENTION_REQUIRED) {
            throw new IllegalStateException("Pause the active shift before intervening.");
        }
        if (revision != expectedRevision) {
            throw new IllegalStateException("The operation changed. Review the current assignments and request a new preview.");
        }
    }

    private PreparedPreview requirePreview(UUID id, long expectedRevision) {
        requireIntervention(expectedRevision);
        if (id == null || !id.equals(pendingPreviewId())) {
            throw new IllegalStateException("The preview is no longer valid. Request a new preview.");
        }
        return preparedPreview;
    }

    private void changeRevision() {
        revision++;
        expirePreview();
    }

    public void expirePreview() {
        preparedPreview = null;
        optimizationRequestId = null;
    }

    private UUID pendingPreviewId() {
        return preparedPreview == null ? null : preparedPreview.id();
    }

    private DriverRun findDriver(UUID id) {
        return drivers.stream().filter(driver -> driver.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Choose a driver from this shift."));
    }

    private List<Stop> selectDeliveries(PreviewRequest request, DriverRun source, boolean remove) {
        List<UUID> ids = request.deliveryIds() == null ? List.of() : request.deliveryIds();
        if (remove || request.action() == Action.REASSIGN_ALL) {
            if (!ids.isEmpty() || source == null) {
                throw new IllegalArgumentException("Supply a source and leave the delivery selection empty for this action.");
            }
            List<Stop> eligible = source.outstanding.stream()
                    .filter(stop -> deliveries.get(stop.id()).state != DeliveryState.SERVICING).toList();
            if (eligible.isEmpty() && !remove) throw new IllegalArgumentException("This driver has no transferable deliveries.");
            return eligible;
        }
        if (ids.isEmpty()) throw new IllegalArgumentException("Select at least one outstanding delivery.");
        Set<UUID> unique = new HashSet<>();
        List<Stop> selected = new ArrayList<>();
        for (UUID id : ids) {
            DeliveryRun delivery = deliveries.get(id);
            if (!unique.add(id) || delivery == null || delivery.owner != source
                    || delivery.state == DeliveryState.COMPLETED || delivery.state == DeliveryState.SERVICING) {
                throw new IllegalArgumentException("Select distinct outstanding deliveries belonging to the source and outside active service.");
            }
            selected.add(delivery.stop);
        }
        return List.copyOf(selected);
    }

    private int unassignedCount() {
        return (int) deliveries.values().stream().filter(delivery -> delivery.state == DeliveryState.UNASSIGNED).count();
    }

    private boolean recoveryPossible() {
        return drivers.stream().anyMatch(DriverRun::eligible);
    }

    private void requireRecovery() {
        status = Status.INTERVENTION_REQUIRED;
        record(EventType.SHIFT_INTERVENTION_REQUIRED, null, null,
                (totals.deliveries() - completedStops) + " deliveries remain. "
                        + (recoveryPossible() ? "Assign outstanding deliveries to resume the shift."
                        : "No eligible drivers remain to take deliveries."));
    }

    private DriverImpact impact(DriverChange change) {
        DriverRun driver = change.driver();
        Estimate current = currentEstimate(driver);
        Estimate revised = change.estimate();
        return new DriverImpact(driver.id(), driver.assignment.name(), driver.outstanding.size(), change.stops().size(),
                current.completionMillis(), revised.completionMillis(), revised.distanceMeters() - current.distanceMeters(),
                revised.driveMillis() - current.driveMillis());
    }

    private Long projectedFleetFinish(List<DriverChange> changes, DriverRun source, DriverRun receiver, int selection) {
        int unassigned = unassignedCount() + (receiver == null ? selection : 0) - (source == null ? selection : 0);
        if (unassigned > 0) return null;
        long finish = elapsedMillis;
        for (DriverRun driver : drivers) {
            DriverChange change = changes.stream().filter(candidate -> candidate.driver() == driver).findFirst().orElse(null);
            Estimate estimate = change == null ? currentEstimate(driver) : change.estimate();
            int stops = change == null ? driver.outstanding.size() : change.stops().size();
            if (estimate.completionMillis() == null) {
                if (stops > 0) return null;
            } else {
                finish = Math.max(finish, estimate.completionMillis());
            }
        }
        return finish;
    }

    private DriverChange planRoute(DriverRun driver, List<Stop> stops, boolean remove) {
        return planRoute(driver, stops, remove, routing);
    }

    private DriverChange planRoute(DriverRun driver, List<Stop> stops, boolean remove, RouteResolver resolver) {
        if (remove || !driver.eligible()) {
            return new DriverChange(driver, stops, List.of(), List.of(), false, remove, Estimate.UNAVAILABLE);
        }
        List<Stop> destinations = new ArrayList<>(stops);
        destinations.add(scenario.depot());
        List<TravelLeg> previous = driver.route.subList(driver.legIndex, driver.route.size());
        boolean keepCurrent = !previous.isEmpty()
                && driver.leg().destination().id().equals(destinations.getFirst().id());
        Map<Edge, TravelLeg> existing = new HashMap<>();
        for (TravelLeg leg : previous) existing.put(leg.edge(), leg);
        List<TravelLeg> proposed = new ArrayList<>();
        GeoPoint origin = driver.position(elapsedMillis);
        IncidentEngine engine = incidentEngine(driver);
        for (Stop destination : destinations) {
            boolean first = proposed.isEmpty();
            boolean continuingDisruption = first && !keepCurrent && (driver.hold != null || driver.traffic != null);
            TravelLeg segment;
            if (first && keepCurrent) {
                segment = previous.getFirst();
            } else {
                Edge edge = new Edge(origin, destination.id());
                TravelLeg existingLeg = existing.get(edge);
                if (existingLeg != null) {
                    segment = existingLeg;
                } else {
                    Leg leg = resolveLeg(origin, destination, resolver);
                    List<ScheduledIncident> schedule = continuingDisruption
                            ? List.of() : engine.replacementLeg(driver.id(), origin, destination.id(), leg.driveMillis());
                    segment = new TravelLeg(leg, origin).withIncidents(schedule);
                }
            }
            int from = first && keepCurrent ? driver.nextIncident : 0;
            List<ScheduledIncident> edgeIncidents = continuingDisruption
                    || (first && keepCurrent && driver.state == DriverState.SERVICING)
                    ? List.of() : segment.incidents().subList(from, segment.incidents().size()).stream()
                            .filter(incident -> !driverIncident(incident)).toList();
            proposed.add(segment.withIncidents(edgeIncidents));
            origin = segment.end();
        }

        List<ScheduledIncident> deferred = rescheduleDriverIncidents(driver, proposed, keepCurrent);
        Estimate estimate = estimate(driver, proposed, stops.size(), keepCurrent);
        long scheduledDelay = proposed.stream().flatMap(segment -> segment.incidents().stream())
                .mapToLong(ScheduledIncident::durationMillis).reduce(0, Math::addExact);
        Math.addExact(estimate.completionMillis(), scheduledDelay);
        return new DriverChange(driver, stops, List.copyOf(proposed), deferred, keepCurrent, false, estimate);
    }

    private Leg resolveLeg(GeoPoint origin, Stop destination, RouteResolver resolver) {
        if (resolver == null) throw new IllegalStateException("Road routing is unavailable for this shift.");
        Leg leg = resolver.route(origin, destination);
        if (leg == null || !destination.equals(leg.destination()) || !origin.equals(leg.coordinates().getFirst())) {
            throw new IllegalStateException("Road routing did not return a usable leg for " + destination.name() + ".");
        }
        return leg;
    }

    private List<ScheduledIncident> rescheduleDriverIncidents(DriverRun driver, List<TravelLeg> proposed,
                                                             boolean keepCurrent) {
        List<ScheduledIncident> pending = new ArrayList<>();
        long exposure = 0;
        long originalProgress = nominalProgress(driver);
        for (int index = driver.legIndex; index < driver.route.size(); index++) {
            TravelLeg leg = driver.route.get(index);
            boolean current = index == driver.legIndex;
            if (current && driver.state == DriverState.SERVICING) continue;
            int first = current ? driver.nextIncident : 0;
            long progress = current ? originalProgress : 0;
            for (ScheduledIncident incident : leg.incidents().subList(first, leg.incidents().size())) {
                if (driverIncident(incident)) {
                    pending.add(atOffset(incident, Math.addExact(exposure,
                            Math.max(0, incident.drivingOffsetMillis() - progress))));
                }
            }
            exposure = Math.addExact(exposure, leg.leg().driveMillis() - progress);
        }
        for (ScheduledIncident incident : driver.deferred) {
            pending.add(atOffset(incident, Math.addExact(exposure, incident.drivingOffsetMillis())));
        }

        long start = 0;
        for (int index = 0; index < proposed.size(); index++) {
            if (index == 0 && keepCurrent && driver.state == DriverState.SERVICING) continue;
            TravelLeg leg = proposed.get(index);
            long progress = index == 0 && keepCurrent ? originalProgress : 0;
            long end = Math.addExact(start, leg.leg().driveMillis() - progress);
            List<ScheduledIncident> events = new ArrayList<>(leg.incidents());
            for (ScheduledIncident incident : pending) {
                long offset = incident.drivingOffsetMillis();
                if (offset >= start && offset < end) events.add(atOffset(incident, offset - start + progress));
            }
            events.sort(Comparator.comparingLong(ScheduledIncident::drivingOffsetMillis)
                    .thenComparingInt(incident -> switch (incident.type()) {
                        case VEHICLE_BREAKDOWN -> 1;
                        case FLAT_TIRE -> 2;
                        default -> 0;
                    }));
            proposed.set(index, leg.withIncidents(events));
            start = end;
        }
        long plannedExposure = start;
        return pending.stream().filter(incident -> incident.drivingOffsetMillis() >= plannedExposure)
                .map(incident -> atOffset(incident, incident.drivingOffsetMillis() - plannedExposure)).toList();
    }

    private static boolean driverIncident(ScheduledIncident incident) {
        return incident.type() == Type.FLAT_TIRE || incident.type() == Type.VEHICLE_BREAKDOWN;
    }

    private static ScheduledIncident atOffset(ScheduledIncident incident, long offset) {
        return new ScheduledIncident(incident.type(), offset, incident.durationMillis());
    }

    private long nominalProgress(DriverRun driver) {
        if (!driver.traveling() || driver.movingDurationMillis == 0) return 0;
        if (driver.traffic == null) return driver.movingElapsed(elapsedMillis);
        // Use nominal road time as the exposure measure even when congestion slows movement.
        return BigInteger.valueOf(driver.movingElapsed(elapsedMillis)).multiply(BigInteger.valueOf(driver.leg().driveMillis()))
                .divide(BigInteger.valueOf(driver.movingDurationMillis)).longValueExact();
    }

    private Estimate currentEstimate(DriverRun driver) {
        if (!driver.eligible()) return Estimate.UNAVAILABLE;
        if (driver.state == DriverState.FINISHED) return new Estimate(driver.finishedAtMillis, 0, 0);
        if (driver.state == DriverState.READY) return new Estimate(driver.plannedCompletionMillis, 0, 0);
        return estimate(driver, driver.route.subList(driver.legIndex, driver.route.size()), driver.outstanding.size(), true);
    }

    private Estimate estimate(DriverRun driver, List<TravelLeg> route, int stops, boolean keepCurrent) {
        long nominal = 0;
        long meters = 0;
        for (TravelLeg segment : route) {
            nominal = Math.addExact(nominal, segment.leg().driveMillis());
            meters = Math.addExact(meters, segment.leg().distanceMeters());
        }
        long service = stops * SERVICE_MILLIS;
        if (keepCurrent && driver.state == DriverState.SERVICING) {
            nominal -= driver.leg().driveMillis();
            meters -= driver.leg().distanceMeters();
            service -= SERVICE_MILLIS - (driver.boundaryMillis - elapsedMillis);
        } else if (keepCurrent && driver.traveling()) {
            nominal -= nominalProgress(driver);
            long currentMeters = driver.leg().distanceMeters();
            meters -= currentMeters - Math.round(currentMeters * (1 - driver.travelFraction(elapsedMillis)));
        }
        long estimatedDrive = Math.addExact(nominal, remainingTraffic(driver));
        if (driver.hold != null) estimatedDrive = Math.addExact(estimatedDrive, driver.hold.recoveryAtMillis - elapsedMillis);
        long finish = Math.addExact(elapsedMillis, Math.addExact(estimatedDrive, service));
        return new Estimate(finish, nominal, meters);
    }

    private long remainingTraffic(DriverRun driver) {
        if (driver.traffic == null) return 0;
        return driver.extraTravelMillis() - (driver.movingElapsed(elapsedMillis) - nominalProgress(driver));
    }

    private IncidentConfig configFor(DriverRun driver) {
        return driver.id().equals(forcedIncidentDriverId) ? IncidentConfig.only(forcedIncident) : incidentConfig;
    }

    private IncidentEngine incidentEngine(DriverRun driver) {
        return new IncidentEngine(seed, configFor(driver));
    }

    private void install(DriverChange change) {
        DriverRun driver = change.driver();
        driver.outstanding.clear();
        driver.outstanding.addAll(change.stops());
        if (!driver.eligible()) return;
        boundaries.remove(driver);
        if (change.remove()) {
            remove(driver);
            return;
        }
        boolean redispatch = driver.state == DriverState.FINISHED;
        if (!change.keepCurrent() && driver.traveling()) storeTravel(driver, driver.travelFraction(elapsedMillis));
        long trafficRemaining = remainingTraffic(driver);
        if (!change.keepCurrent() && driver.traffic != null) {
            driver.traffic.delayMillis += driver.extraTravelMillis() - trafficRemaining;
        }
        driver.legIndex = 0;
        driver.route = change.route();
        driver.deferred = change.deferred();
        driver.nextIncident = 0;
        if (driver.state == DriverState.SERVICING) {
            boundaries.add(driver);
        } else if (change.keepCurrent()) {
            queueTravel(driver);
        } else {
            if (redispatch) {
                record(EventType.DRIVER_REDISPATCHED, driver, null, driver.assignment.name() + " was dispatched from the depot.");
                driver.finishedAtMillis = null;
                driver.returnedToDepot = false;
            }
            restartTravel(driver, trafficRemaining);
        }
        record(EventType.ROUTE_MODIFIED, driver, null, driver.assignment.name() + "'s operational route was updated.");
    }

    private void restartTravel(DriverRun driver, long trafficRemaining) {
        if (driver.hold == null && driver.traffic == null) {
            depart(driver);
            return;
        }
        driver.departedAtMillis = elapsedMillis;
        driver.stoppedMillis = 0;
        driver.movingDurationMillis = driver.leg().driveMillis() + trafficRemaining;
        if (driver.traffic != null) {
            long holdRemaining = driver.hold == null ? 0 : driver.hold.recoveryAtMillis - elapsedMillis;
            driver.traffic.recoveryAtMillis = elapsedMillis + driver.movingDurationMillis + holdRemaining;
        }
        if (!driver.returningToDepot()) deliveries.get(driver.leg().destination().id()).state = DeliveryState.EN_ROUTE;
        queueTravel(driver);
    }

    private void queueTravel(DriverRun driver) {
        if (driver.hold == null) scheduleTravelBoundary(driver);
        else enqueue(driver, Boundary.RECOVERY, driver.hold.recoveryAtMillis);
    }

    private void remove(DriverRun driver) {
        GeoPoint position = driver.position(elapsedMillis);
        if (driver.traveling()) storeTravel(driver, driver.travelFraction(elapsedMillis));
        if (driver.traffic != null) {
            interruptIncident(driver, driver.traffic, driver.traffic.durationMillis - remainingTraffic(driver));
            driver.traffic = null;
        }
        if (driver.hold != null) {
            interruptIncident(driver, driver.hold, elapsedMillis - driver.hold.occurredAtMillis);
            driver.hold = null;
        }
        driver.state = DriverState.REMOVED;
        driver.stationaryPosition = position;
        driver.route = List.of();
        driver.legIndex = 0;
        driver.returnedToDepot = false;
        driver.finishedAtMillis = null;
        record(EventType.DRIVER_REMOVED, driver, null, driver.assignment.name() + " was removed from service.");
        record(EventType.ROUTE_MODIFIED, driver, null, driver.assignment.name() + "'s remaining route was withdrawn.");
    }

    private void interruptIncident(DriverRun driver, IncidentRun incident, long incurredDelay) {
        incident.status = IncidentStatus.INTERRUPTED;
        incident.delayMillis = incurredDelay;
        incident.recoveryAtMillis = null;
        record(EventType.INCIDENT_INTERRUPTED, driver, incident.destination,
                "Incident #" + incident.id + " stopped affecting fleet operations when "
                        + driver.assignment.name() + " was removed from service.");
    }

    private void storeTravel(DriverRun driver, double fraction) {
        List<GeoPoint> geometry = driver.segment().path().traveled(fraction);
        if (!geometry.isEmpty()) driver.completedTravel.add(geometry);
        driver.distanceMeters += driver.leg().distanceMeters() * fraction;
        driver.traveledMillis += driver.movingElapsed(elapsedMillis);
    }

    private Driver snapshot(DriverRun driver) {
        List<List<GeoPoint>> completed = new ArrayList<>(driver.completedTravel);
        List<List<GeoPoint>> remaining = new ArrayList<>();
        if (driver.traveling()) {
            double fraction = driver.travelFraction(elapsedMillis);
            List<GeoPoint> traveled = driver.segment().path().traveled(fraction);
            if (!traveled.isEmpty()) completed.add(traveled);
            List<GeoPoint> ahead = driver.segment().path().remaining(fraction);
            if (!ahead.isEmpty()) remaining.add(ahead);
        }
        int upcoming = driver.legIndex + (driver.traveling() || driver.state == DriverState.SERVICING ? 1 : 0);
        for (int index = upcoming; index < driver.route.size(); index++) {
            remaining.add(driver.route.get(index).leg().coordinates());
        }
        Type active = switch (driver.state) {
            case IMMOBILIZED -> driver.hold.type;
            case DELAYED -> driver.traffic.type;
            case UNAVAILABLE -> driver.unavailableIncident;
            default -> null;
        };
        Stop destination = driver.route.isEmpty() ? null : driver.leg().destination();
        long traveledMillis = driver.traveledMillis + (driver.traveling() ? driver.movingElapsed(elapsedMillis) : 0);
        return new Driver(driver.id(), driver.assignment.name(), driver.state, driver.position(elapsedMillis), destination,
                driver.outstanding.stream().map(Stop::id).toList(), List.copyOf(driver.completed),
                currentEstimate(driver).completionMillis(), driver.finishedAtMillis, active, List.copyOf(completed),
                List.copyOf(remaining), driver.returnedToDepot, traveledMillis);
    }

    private Summary summarize() {
        int returned = 0;
        int unavailable = 0;
        int removed = 0;
        double distance = 0;
        long actualDrive = 0;
        long actualService = completedStops * SERVICE_MILLIS;
        for (DriverRun driver : drivers) {
            distance += driver.distanceMeters;
            actualDrive += driver.traveledMillis;
            if (driver.traveling()) {
                distance += driver.leg().distanceMeters() * driver.travelFraction(elapsedMillis);
                actualDrive += driver.movingElapsed(elapsedMillis);
            } else if (driver.state == DriverState.SERVICING) {
                actualService += SERVICE_MILLIS - (driver.boundaryMillis - elapsedMillis);
            }
            if (driver.state == DriverState.UNAVAILABLE) {
                unavailable++;
            } else if (driver.state == DriverState.REMOVED) {
                removed++;
            } else if (driver.returnedToDepot) {
                returned++;
            }
        }
        Map<Type, Integer> counts = new EnumMap<>(Type.class);
        long delayMillis = 0;
        for (IncidentRun incident : incidents) {
            counts.merge(incident.type, 1, Integer::sum);
            if (incident.status != IncidentStatus.ACTIVE) {
                delayMillis += incident.delayMillis;
            } else {
                DriverRun driver = findDriver(incident.driverId);
                delayMillis += incident == driver.hold ? elapsedMillis - incident.occurredAtMillis
                        : incident.durationMillis - remainingTraffic(driver);
            }
        }
        boolean deliveriesComplete = completedStops == totals.deliveries();
        boolean fleetRecovered = unavailable == 0 && removed == 0
                && drivers.stream().allMatch(driver -> driver.state == DriverState.FINISHED);
        boolean complete = deliveriesComplete && fleetRecovered;
        return new Summary(elapsedMillis, completedStops, totals.deliveries(), totals.driveMillis(),
                totals.deliveries() * SERVICE_MILLIS, totals.distanceMeters(), returned, drivers.size(),
                totals.plannedCompletionMillis(), totals.deliveries() - completedStops, unavailable, incidents.size(),
                Map.copyOf(counts), delayMillis, complete ? elapsedMillis - totals.plannedCompletionMillis() : null,
                preset, Long.toString(seed), complete ? Outcome.COMPLETE : Outcome.INCOMPLETE, forcedIncident,
                Math.round(distance), unassignedCount(), removed, interventionCount, reassigned.size(),
                reassignmentOperations, deliveriesComplete ? Outcome.COMPLETE : Outcome.INCOMPLETE,
                fleetRecovered ? Outcome.COMPLETE : Outcome.INCOMPLETE, incidentConfig, forcedIncidentDriverId,
                actualDrive, actualService, optimizations.size(), recoveredByOptimization.size(), List.copyOf(optimizations));
    }

    private void advanceTo(long targetMillis) {
        while (!boundaries.isEmpty() && boundaries.element().boundaryMillis <= targetMillis) {
            DriverRun driver = boundaries.remove();
            elapsedMillis = driver.boundaryMillis;
            reachBoundary(driver);
        }
        if (boundaries.isEmpty()) {
            changeRevision();
            if (completedStops < totals.deliveries()) {
                requireRecovery();
            } else {
                status = Status.COMPLETED;
                if (drivers.stream().allMatch(driver -> driver.state == DriverState.FINISHED)) {
                    record(EventType.SHIFT_COMPLETED, null, null, "Shift completed.");
                } else {
                    record(EventType.SHIFT_INCOMPLETE, null, null,
                            "All deliveries completed. Fleet recovery is incomplete.");
                }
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
        driver.completed.add(destination.id());
        driver.outstanding.removeFirst();
        deliveries.get(destination.id()).state = DeliveryState.COMPLETED;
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
        storeTravel(driver, 1);
        if (driver.returningToDepot()) {
            driver.finish(elapsedMillis, driver.segment().end(), true);
            record(EventType.DEPOT_RETURN, driver, destination, name + " returned to the depot.");
        } else {
            driver.state = DriverState.SERVICING;
            deliveries.get(destination.id()).state = DeliveryState.SERVICING;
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
        if (!driver.returningToDepot()) deliveries.get(leg.destination().id()).state = DeliveryState.EN_ROUTE;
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
                offset += BigInteger.valueOf(offset).multiply(BigInteger.valueOf(driver.extraTravelMillis()))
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
                long incurred = driver.traffic.delayMillis + driver.movingElapsed(elapsedMillis)
                        - next.drivingOffsetMillis();
                resolve(driver, driver.traffic, incurred, "ended when the driver stopped");
                driver.traffic = null;
            }
            storeTravel(driver, driver.travelFraction(elapsedMillis));
            makeUnavailable(driver, next.type(), position);
            return;
        }

        IncidentRun incident = observe(driver, next.type(), next.durationMillis(), driver.leg().destination());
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
        driver.stoppedMillis += elapsedMillis - driver.holdStartedAt();
        resolve(driver, hold, hold.durationMillis, "cleared");
        driver.hold = null;
        driver.state = driver.traffic == null ? DriverState.EN_ROUTE : DriverState.DELAYED;
        scheduleTravelBoundary(driver);
    }

    private void makeUnavailable(DriverRun driver, Type type, GeoPoint position) {
        Stop destination = type == Type.SICK_DRIVER ? null : driver.leg().destination();
        if (destination != null && !driver.returningToDepot()) {
            deliveries.get(destination.id()).state = DeliveryState.ASSIGNED;
        }
        driver.state = DriverState.UNAVAILABLE;
        driver.route = List.of();
        driver.stationaryPosition = position;
        driver.returnedToDepot = false;
        driver.unavailableIncident = type;
        IncidentRun incident = observe(driver, type, 0, destination);
        incident.status = IncidentStatus.REQUIRES_INTERVENTION;
    }

    private IncidentRun observe(DriverRun driver, Type type, long durationMillis, Stop destination) {
        IncidentRun incident = new IncidentRun(incidents.size() + 1, type, driver.assignment.driverId(),
                elapsedMillis, durationMillis, destination);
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
        record(EventType.INCIDENT_RESOLVED, driver, incident.destination,
                label + " " + action + " for " + driver.assignment.name() + ".");
    }

    private void record(EventType type, DriverRun driver, Stop destination, String message) {
        record(type, driver, destination, message, null);
    }

    private void record(EventType type, DriverRun driver, Stop destination, String message,
                        DispatchOptimization.Approval optimization) {
        String id = type.name() + "-" + eventCounts.merge(type, 1, Integer::sum);
        events.add(new Event(elapsedMillis, type, driver == null ? null : driver.id(),
                destination == null ? null : destination.id(), message, id, optimization));
    }

    private void requireStatus(Status expected, String message) {
        if (status != expected) {
            throw new IllegalStateException(message);
        }
    }

    public enum Status { READY, RUNNING, PAUSED, INTERVENTION_REQUIRED, COMPLETED }

    public enum DriverState { READY, EN_ROUTE, DELAYED, IMMOBILIZED, SERVICING, FINISHED, UNAVAILABLE, REMOVED }

    public enum DeliveryState { ASSIGNED, EN_ROUTE, SERVICING, COMPLETED, UNASSIGNED }

    public enum IncidentStatus { ACTIVE, RESOLVED, REQUIRES_INTERVENTION, INTERRUPTED }

    public enum Outcome { COMPLETE, INCOMPLETE }

    private enum Boundary { ARRIVAL, SERVICE_COMPLETE, INCIDENT, RECOVERY }

    public enum EventType {
        SHIFT_STARTED, LEG_STARTED, DRIVER_IDLE, SERVICE_STARTED, DELIVERY_COMPLETED, DEPOT_RETURN,
        SHIFT_PAUSED, SHIFT_RESUMED, SPEED_CHANGED, INCIDENT_OCCURRED, INCIDENT_RESOLVED, INCIDENT_INTERRUPTED,
        SHIFT_COMPLETED, SHIFT_INCOMPLETE, SHIFT_INTERVENTION_REQUIRED, SHIFT_RECOVERED, SHIFT_TERMINATED,
        INCIDENT_ACKNOWLEDGED, DELIVERY_REASSIGNED, DELIVERY_UNASSIGNED, DRIVER_REMOVED, DRIVER_REDISPATCHED,
        ROUTE_MODIFIED, OPTIMIZATION_APPROVED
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
                           int resolvedIncidents, boolean developmentIncidentsEnabled, Type forcedIncident,
                           UUID forcedIncidentDriverId, long revision, List<Delivery> deliveries,
                           boolean recoveryPossible, UUID pendingPreviewId) {}

    public record Driver(UUID driverId, String name, DriverState state, GeoPoint position, Stop destination,
                         List<UUID> remainingStopIds, List<UUID> completedStopIds, Long estimatedCompletionMillis,
                         Long finishedAtMillis, Type activeIncidentType, List<List<GeoPoint>> completedTravel,
                         List<List<GeoPoint>> remainingRoute, boolean returnedToDepot, long traveledMillis) {}

    public record Delivery(Stop stop, UUID driverId, DeliveryState state) {}

    public record Event(long elapsedMillis, EventType type, UUID driverId, UUID stopId, String message, String id,
                        DispatchOptimization.Approval optimization) {}

    public record Incident(int id, Type type, UUID driverId, long occurredAtMillis, IncidentStatus status,
                           Long recoveryAtMillis, Long acknowledgedAtMillis) {}

    public record Summary(long elapsedMillis, int completedStops, int totalStops, long totalDriveMillis,
                          long totalServiceMillis, long totalDistanceMeters, int driversReturned, int driverCount,
                          long plannedCompletionMillis, int undeliveredStops, int unavailableDrivers, int incidentCount,
                          Map<Type, Integer> incidentsByType, long incidentDelayMillis, Long completionDifferenceMillis,
                          Preset preset, String seed, Outcome outcome, Type forcedIncident,
                          long actualDistanceMeters, int unassignedStops, int removedDrivers, int interventionCount,
                          int uniqueReassignedDeliveries, int reassignmentOperations, Outcome deliveryOutcome,
                          Outcome fleetOutcome, IncidentConfig incidentConfig, UUID forcedIncidentDriverId,
                          long actualDriveMillis, long actualServiceMillis, int optimizationCount,
                          int uniqueRecoveredDeliveries, List<DispatchOptimization.Approval> optimizations) {}

    @FunctionalInterface
    public interface RouteResolver {
        Leg route(GeoPoint origin, Stop destination);
    }

    public enum Action { REASSIGN, REASSIGN_ALL, UNASSIGN, REMOVE_DRIVER }

    public record PreviewRequest(Action action, Long revision, UUID sourceDriverId, UUID receivingDriverId,
                                 List<UUID> deliveryIds) {}

    public record Preview(UUID id, long revision, Action action, UUID sourceDriverId, UUID receivingDriverId,
                          List<Stop> deliveries, List<DriverImpact> drivers, Long revisedFleetCompletionMillis,
                          List<String> warnings) {}

    public record DriverImpact(UUID driverId, String name, int currentRemainingCount, int proposedRemainingCount,
                               Long currentEstimatedCompletionMillis, Long revisedEstimatedCompletionMillis,
                               long distanceDeltaMeters, long travelDeltaMillis) {}

    private record PreparedPreview(UUID id, Preview intervention, DispatchOptimization.Preview optimization,
                                   List<DriverChange> changes) {}

    private record DriverChange(DriverRun driver, List<Stop> stops, List<TravelLeg> route,
                                List<ScheduledIncident> deferred, boolean keepCurrent, boolean remove,
                                Estimate estimate) {}

    private record Estimate(Long completionMillis, long driveMillis, long distanceMeters) {
        static final Estimate UNAVAILABLE = new Estimate(null, 0, 0);
    }

    private static final class DeliveryRun {
        private final Stop stop;
        private DriverRun owner;
        private DeliveryState state = DeliveryState.ASSIGNED;

        private DeliveryRun(Stop stop, DriverRun owner) {
            this.stop = stop;
            this.owner = owner;
        }

        private Delivery snapshot() {
            return new Delivery(stop, owner == null ? null : owner.id(), state);
        }
    }

    private static final class IncidentRun {
        private final int id;
        private final Type type;
        private final UUID driverId;
        private final long occurredAtMillis;
        private final long durationMillis;
        private IncidentStatus status = IncidentStatus.ACTIVE;
        private Long recoveryAtMillis;
        private long delayMillis;
        private Long acknowledgedAtMillis;
        private final Stop destination;

        private IncidentRun(int id, Type type, UUID driverId, long occurredAtMillis, long durationMillis,
                            Stop destination) {
            this.id = id;
            this.type = type;
            this.driverId = driverId;
            this.occurredAtMillis = occurredAtMillis;
            this.durationMillis = durationMillis;
            this.destination = destination;
        }

        private Incident snapshot() {
            return new Incident(id, type, driverId, occurredAtMillis, status, recoveryAtMillis, acknowledgedAtMillis);
        }
    }

    private record Edge(GeoPoint origin, UUID destinationId) {}

    private record TravelLeg(Leg leg, RoadPath path, Edge edge, List<ScheduledIncident> incidents) {
        private TravelLeg(Leg leg, GeoPoint origin) {
            this(leg, new RoadPath(leg.coordinates()), new Edge(origin, leg.destination().id()), List.of());
        }

        private TravelLeg withIncidents(List<ScheduledIncident> schedule) {
            return new TravelLeg(leg, path, edge, List.copyOf(schedule));
        }

        private GeoPoint end() {
            return leg.coordinates().getLast();
        }
    }

    private static final class DriverRun {
        private final Assignment assignment;
        private final int order;
        private final Stop depot;
        private final List<Stop> originalStops;
        private final List<TravelLeg> originalRoute;
        private final List<Long> driveTimes;
        private final long plannedCompletionMillis;

        private final List<Stop> outstanding = new ArrayList<>();
        private final List<UUID> completed = new ArrayList<>();
        private final List<List<GeoPoint>> completedTravel = new ArrayList<>();
        private List<TravelLeg> route;
        // Driver-level incidents beyond the route retain their remaining nominal driving offsets.
        private List<ScheduledIncident> deferred;
        private DriverState state;
        private int legIndex;
        private int nextIncident;
        private long departedAtMillis;
        private long stoppedMillis;
        private long movingDurationMillis;
        private long boundaryMillis;
        private Boundary nextBoundary;
        private Long finishedAtMillis;
        private IncidentRun hold;
        private IncidentRun traffic;
        private Type unavailableIncident;
        private GeoPoint stationaryPosition;
        private boolean returnedToDepot;
        private double distanceMeters;
        private long traveledMillis;

        private DriverRun(Assignment assignment, Stop depot, int order) {
            this.assignment = assignment;
            this.depot = depot;
            this.order = order;
            List<Leg> legs = assignment.legs();
            originalStops = legs.subList(0, Math.max(0, legs.size() - 1)).stream().map(Leg::destination).toList();
            List<TravelLeg> original = new ArrayList<>();
            GeoPoint origin = depot.position();
            for (Leg leg : legs) {
                TravelLeg segment = new TravelLeg(leg, origin);
                original.add(segment);
                origin = segment.end();
            }
            originalRoute = List.copyOf(original);
            driveTimes = legs.stream().map(Leg::driveMillis).toList();
            long driveMillis = legs.stream().mapToLong(Leg::driveMillis).reduce(0, Math::addExact);
            plannedCompletionMillis = Math.addExact(driveMillis, originalStops.size() * SERVICE_MILLIS);
        }

        private void reset() {
            state = DriverState.READY;
            route = originalRoute;
            deferred = List.of();
            outstanding.clear();
            outstanding.addAll(originalStops);
            legIndex = 0;
            completed.clear();
            completedTravel.clear();
            distanceMeters = 0;
            traveledMillis = 0;
            returnedToDepot = false;
            finishedAtMillis = null;
            hold = null;
            traffic = null;
            unavailableIncident = null;
            stationaryPosition = depot.position();
        }

        private UUID id() {
            return assignment.driverId();
        }

        private void installSchedule(DriverSchedule schedule) {
            List<TravelLeg> scheduled = new ArrayList<>();
            for (int i = 0; i < route.size(); i++) {
                scheduled.add(route.get(i).withIncidents(schedule.legs().get(i)));
            }
            route = List.copyOf(scheduled);
        }

        private void finish(long elapsedMillis, GeoPoint position, boolean returned) {
            state = DriverState.FINISHED;
            route = List.of();
            legIndex = 0;
            stationaryPosition = position;
            returnedToDepot = returned;
            finishedAtMillis = elapsedMillis;
        }

        private TravelLeg segment() {
            return route.get(legIndex);
        }

        private Leg leg() {
            return segment().leg();
        }

        private boolean returningToDepot() {
            return leg().destination().id().equals(depot.id());
        }

        private List<ScheduledIncident> legIncidents() {
            return segment().incidents();
        }

        private boolean traveling() {
            return state == DriverState.EN_ROUTE || state == DriverState.DELAYED || state == DriverState.IMMOBILIZED;
        }

        private boolean eligible() {
            return state != DriverState.UNAVAILABLE && state != DriverState.REMOVED;
        }

        private long extraTravelMillis() {
            return movingDurationMillis - leg().driveMillis();
        }

        private long holdStartedAt() {
            return Math.max(departedAtMillis, hold.occurredAtMillis);
        }

        private long movingElapsed(long elapsedMillis) {
            long movingThrough = hold == null ? elapsedMillis : holdStartedAt();
            return movingThrough - departedAtMillis - stoppedMillis;
        }

        private double travelFraction(long elapsedMillis) {
            if (movingDurationMillis == 0) return 1;
            return Math.clamp((double) movingElapsed(elapsedMillis) / movingDurationMillis, 0, 1);
        }

        private GeoPoint travelPosition(long elapsedMillis) {
            return segment().path().positionAt(travelFraction(elapsedMillis));
        }

        private GeoPoint position(long elapsedMillis) {
            if (traveling()) return travelPosition(elapsedMillis);
            if (state == DriverState.SERVICING) return segment().end();
            return stationaryPosition;
        }
    }

    private record ShiftTotals(int deliveries, long driveMillis, long distanceMeters, long plannedCompletionMillis) {
        private static ShiftTotals calculate(List<DriverRun> drivers) {
            int deliveries = 0;
            long driveMillis = 0;
            long distanceMeters = 0;
            long plannedCompletionMillis = 0;
            for (DriverRun driver : drivers) {
                deliveries = Math.addExact(deliveries, driver.originalStops.size());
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
