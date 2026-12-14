package com.routeforge.application.dispatch;

import com.routeforge.application.dispatch.DispatchScenarios.PreparedScenario;
import com.routeforge.application.planning.ProviderPlanningService.DynamicRouting;
import com.routeforge.domain.routing.TravelCost;
import com.routeforge.optimization.DynamicOptimizer;
import com.routeforge.optimization.DynamicOptimizer.Edge;
import com.routeforge.optimization.DynamicOptimizer.Mode;
import com.routeforge.provider.GeoPoint;
import com.routeforge.simulation.DispatchOptimization;
import com.routeforge.simulation.DispatchOptimization.DriverGeometry;
import com.routeforge.simulation.DispatchOptimization.GeometryRequest;
import com.routeforge.simulation.DispatchOptimization.Work;
import com.routeforge.simulation.DispatchSimulation;
import com.routeforge.simulation.DispatchSimulation.Leg;
import com.routeforge.simulation.DispatchSimulation.Preview;
import com.routeforge.simulation.DispatchSimulation.PreviewRequest;
import com.routeforge.simulation.DispatchSimulation.Scenario;
import com.routeforge.simulation.DispatchSimulation.Snapshot;
import com.routeforge.simulation.IncidentConfig.Preset;
import com.routeforge.simulation.IncidentEngine.Type;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongSupplier;

/** Drives in-memory simulations from the server's monotonic clock on demand. */
@Component
public class DispatchSessions {
    private static final int MAX_SESSIONS = 32;
    private static final long IDLE_NANOS = Duration.ofMinutes(30).toNanos();
    private static final long PREVIEW_NANOS = Duration.ofMinutes(5).toNanos();

    private final Map<UUID, LiveSimulation> sessions = new ConcurrentHashMap<>();
    private final LongSupplier nanoTime;
    private final boolean developmentIncidentsEnabled;
    private final DynamicOptimizer optimizer = new DynamicOptimizer();

    @Autowired
    public DispatchSessions(@Value("${routeforge.dispatch.development-incidents:false}") boolean developmentIncidentsEnabled) {
        this(System::nanoTime, developmentIncidentsEnabled);
    }

    DispatchSessions(LongSupplier nanoTime) {
        this(nanoTime, false);
    }

    DispatchSessions(LongSupplier nanoTime, boolean developmentIncidentsEnabled) {
        this.nanoTime = nanoTime;
        this.developmentIncidentsEnabled = developmentIncidentsEnabled;
    }

    public synchronized Opened open(PreparedScenario prepared) {
        long now = nanoTime.getAsLong();
        sessions.forEach((id, session) -> {
            if (session.expired(now)) {
                synchronized (session) {
                    if (session.expired(now)) {
                        sessions.remove(id, session);
                    }
                }
            }
        });
        if (sessions.size() >= MAX_SESSIONS) {
            throw new DispatchFailure(DispatchFailure.Kind.CAPACITY,
                    "Too many Dispatch simulations are open. Close one of them and try again.");
        }
        UUID id = UUID.randomUUID();
        LiveSimulation session = new LiveSimulation(
                new DispatchSimulation(prepared.scenario(), developmentIncidentsEnabled, prepared.routeResolver()),
                prepared.dynamicRouting(), now);
        sessions.put(id, session);
        return new Opened(id, prepared.scenario(), session.engine.snapshot(), prepared.attribution());
    }

    public Snapshot snapshot(UUID id) {
        return withSession(id, session -> session.engine.snapshot());
    }

    public Snapshot command(UUID id, Command command, CommandOptions options) {
        validateOptions(command, options);
        return withSession(id, session -> {
            DispatchSimulation engine = session.engine;
            switch (command) {
                case START -> engine.start();
                case PAUSE -> engine.pause();
                case RESUME -> engine.resume();
                case RESET -> engine.reset();
                case SET_SPEED -> engine.setSpeed(options.speed());
                case CONFIGURE_INCIDENTS -> engine.configureIncidents(options.preset(), options.seed(),
                        options.forcedIncident(), options.forcedIncidentDriverId());
                case NEW_SEED -> engine.newSeed();
                case ACKNOWLEDGE_INCIDENT -> engine.acknowledge(options.incidentId(), options.revision());
                case END_SHIFT -> engine.terminate(options.revision());
            }
            session.lastTick = session.lastSeen;
            return engine.snapshot();
        });
    }

    private static void validateOptions(Command command, CommandOptions options) {
        if ((command == Command.SET_SPEED) != (options.speed() != null)) {
            throw new IllegalArgumentException("Supply a speed with SET_SPEED only.");
        }
        if (command == Command.CONFIGURE_INCIDENTS) {
            if (options.preset() == null) {
                throw new IllegalArgumentException("Choose an incident preset.");
            }
            if (options.forcedIncidentDriverId() != null && options.forcedIncident() == null) {
                throw new IllegalArgumentException("Choose a forced incident before selecting its driver.");
            }
        } else if (options.preset() != null || options.seed() != null || options.forcedIncident() != null
                || options.forcedIncidentDriverId() != null) {
            throw new IllegalArgumentException("Supply incident settings with CONFIGURE_INCIDENTS only.");
        }
        if ((command == Command.ACKNOWLEDGE_INCIDENT || command == Command.END_SHIFT) != (options.revision() != null)) {
            throw new IllegalArgumentException("Supply the operational revision with ACKNOWLEDGE_INCIDENT or END_SHIFT only.");
        }
        if ((command == Command.ACKNOWLEDGE_INCIDENT) != (options.incidentId() != null)) {
            throw new IllegalArgumentException("Supply an incident ID with ACKNOWLEDGE_INCIDENT only.");
        }
    }

    public Preview preview(UUID id, PreviewRequest request) {
        return withSession(id, session -> {
            Preview preview = session.engine.preview(request);
            session.previewStartedAt = nanoTime.getAsLong();
            return preview;
        });
    }

    public DispatchOptimization.Preview optimize(UUID id, Mode mode, long revision) {
        OptimizationTask task = withSession(id, session -> {
            Work work = session.engine.beginOptimization(mode, revision);
            session.previewStartedAt = session.lastSeen;
            return new OptimizationTask(work, session.dynamicRouting);
        });
        Map<Edge, TravelCost> costs = optimizationCosts(task);
        DynamicOptimizer.Result result;
        try {
            result = optimizer.optimize(task.work().snapshot(costs), mode);
        } catch (ArithmeticException error) {
            throw new IllegalArgumentException("The road estimates exceed the supported optimization range.", error);
        }
        List<GeometryRequest> requests = withSession(id,
                session -> session.engine.optimizationGeometry(task.work(), result, costs));
        List<DriverGeometry> geometry = resolveGeometry(task.routing(), requests);
        return withSession(id, session -> {
            var preview = session.engine.publishOptimization(task.work(), result, geometry);
            session.previewStartedAt = preview.id() == null ? null : session.lastSeen;
            return preview;
        });
    }

    private Map<Edge, TravelCost> optimizationCosts(OptimizationTask task) {
        Work work = task.work();
        if (work.noCandidateWork()) return work.knownCosts();
        if (task.routing() == null) {
            throw new DispatchFailure(DispatchFailure.Kind.INVALID_COMMAND, "Road matrix routing is unavailable for this shift.");
        }
        Map<UUID, Map<UUID, TravelCost>> known = new HashMap<>();
        work.knownCosts().forEach((edge, cost) -> known.computeIfAbsent(edge.originId(), ignored -> new HashMap<>())
                .put(edge.destinationId(), cost));
        var matrix = task.routing().costs(work.origins(), work.destinations(), known);
        Map<Edge, TravelCost> costs = new HashMap<>();
        for (UUID origin : work.origins().keySet()) {
            for (UUID destination : work.destinations().keySet()) {
                TravelCost cost = matrix.costOrNull(origin, destination);
                if (cost != null) costs.put(new Edge(origin, destination), cost);
            }
        }
        return Map.copyOf(costs);
    }

    private List<DriverGeometry> resolveGeometry(DynamicRouting routing, List<GeometryRequest> requests) {
        List<DriverGeometry> geometry = new ArrayList<>();
        Map<GeometryKey, Leg> resolved = new HashMap<>();
        GeoPoint previousEnd = null;
        for (GeometryRequest request : requests) {
            GeoPoint origin = request.continuesGeometry() ? previousEnd : request.origin();
            Leg leg = request.existing();
            if (leg == null || !origin.equals(leg.coordinates().getFirst())) {
                GeometryKey key = new GeometryKey(origin, request.destination().id(), request.cost());
                leg = resolved.computeIfAbsent(key, ignored -> {
                    var road = routing.route(origin, request.destination().id(), request.cost());
                    return new Leg(request.destination(), road.driveMillis(), road.distanceMeters(), road.coordinates());
                });
            }
            previousEnd = leg.coordinates().getLast();
            geometry.add(new DriverGeometry(request.driverId(), leg));
        }
        return List.copyOf(geometry);
    }

    public Snapshot confirm(UUID id, UUID previewId, long revision) {
        return withSession(id, session -> {
            session.engine.confirm(previewId, revision);
            session.previewStartedAt = null;
            return session.engine.snapshot();
        });
    }

    public Snapshot cancel(UUID id, UUID previewId, long revision) {
        return withSession(id, session -> {
            session.engine.cancel(previewId, revision);
            session.previewStartedAt = null;
            return session.engine.snapshot();
        });
    }

    public void close(UUID id) {
        LiveSimulation session = sessions.get(id);
        if (session != null) {
            synchronized (session) {
                sessions.remove(id, session);
            }
        }
    }

    private <T> T withSession(UUID id, Function<LiveSimulation, T> operation) {
        LiveSimulation session = sessions.get(id);
        if (session == null) {
            throw missingSession();
        }
        synchronized (session) {
            long now = nanoTime.getAsLong();
            if (sessions.get(id) != session || session.expired(now)) {
                sessions.remove(id, session);
                throw missingSession();
            }
            session.tick(now);
            try {
                return operation.apply(session);
            } catch (IllegalStateException error) {
                throw new DispatchFailure(DispatchFailure.Kind.INVALID_COMMAND, error.getMessage());
            }
        }
    }

    private static DispatchFailure missingSession() {
        return new DispatchFailure(DispatchFailure.Kind.NOT_FOUND,
                "This simulation has closed or expired. Load the plan to start a new shift.");
    }

    private static final class LiveSimulation {
        private final DispatchSimulation engine;
        private final DynamicRouting dynamicRouting;
        private volatile long lastSeen;
        private long lastTick;
        private Long previewStartedAt;

        private LiveSimulation(DispatchSimulation engine, DynamicRouting dynamicRouting, long now) {
            this.engine = engine;
            this.dynamicRouting = dynamicRouting;
            lastSeen = now;
            lastTick = now;
        }

        private boolean expired(long now) {
            return now - lastSeen >= IDLE_NANOS;
        }

        private void tick(long now) {
            if (previewStartedAt != null && now - previewStartedAt >= PREVIEW_NANOS) {
                engine.expirePreview();
                previewStartedAt = null;
            }
            long elapsed = TimeUnit.NANOSECONDS.toMillis(now - lastTick);
            engine.advance(elapsed);
            lastTick += TimeUnit.MILLISECONDS.toNanos(elapsed);
            lastSeen = now;
        }
    }

    private record OptimizationTask(Work work, DynamicRouting routing) {}

    private record GeometryKey(GeoPoint origin, UUID destinationId, TravelCost cost) {}

    public enum Command { START, PAUSE, RESUME, RESET, SET_SPEED, CONFIGURE_INCIDENTS, NEW_SEED, ACKNOWLEDGE_INCIDENT, END_SHIFT }

    public record CommandOptions(Integer speed, Preset preset, Long seed, Type forcedIncident,
                                 UUID forcedIncidentDriverId, Long revision, Integer incidentId) {}

    public record Opened(UUID id, Scenario scenario, Snapshot snapshot, String attribution) {}
}
