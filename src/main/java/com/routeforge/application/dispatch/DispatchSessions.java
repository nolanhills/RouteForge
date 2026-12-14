package com.routeforge.application.dispatch;

import com.routeforge.application.dispatch.DispatchScenarios.PreparedScenario;
import com.routeforge.simulation.DispatchSimulation;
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

    private final Map<UUID, LiveSimulation> sessions = new ConcurrentHashMap<>();
    private final LongSupplier nanoTime;
    private final boolean developmentIncidentsEnabled;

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
                new DispatchSimulation(prepared.scenario(), developmentIncidentsEnabled, prepared.routeResolver()), now);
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
        return withSession(id, session -> session.engine.preview(request));
    }

    public Snapshot confirm(UUID id, UUID previewId, long revision) {
        return withSession(id, session -> {
            session.engine.confirm(previewId, revision);
            return session.engine.snapshot();
        });
    }

    public Snapshot cancel(UUID id, UUID previewId, long revision) {
        return withSession(id, session -> {
            session.engine.cancel(previewId, revision);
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

    /** Route previews serialize with mutations in this shift but leave other tabs free to operate. */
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
        private volatile long lastSeen;
        private long lastTick;

        private LiveSimulation(DispatchSimulation engine, long now) {
            this.engine = engine;
            lastSeen = now;
            lastTick = now;
        }

        private boolean expired(long now) {
            return now - lastSeen >= IDLE_NANOS;
        }

        private void tick(long now) {
            long elapsed = TimeUnit.NANOSECONDS.toMillis(now - lastTick);
            engine.advance(elapsed);
            lastTick += TimeUnit.MILLISECONDS.toNanos(elapsed);
            lastSeen = now;
        }
    }

    public enum Command { START, PAUSE, RESUME, RESET, SET_SPEED, CONFIGURE_INCIDENTS, NEW_SEED, ACKNOWLEDGE_INCIDENT, END_SHIFT }

    public record CommandOptions(Integer speed, Preset preset, Long seed, Type forcedIncident,
                                 UUID forcedIncidentDriverId, Long revision, Integer incidentId) {}

    public record Opened(UUID id, Scenario scenario, Snapshot snapshot, String attribution) {}
}
