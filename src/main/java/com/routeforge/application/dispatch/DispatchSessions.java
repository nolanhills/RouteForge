package com.routeforge.application.dispatch;

import com.routeforge.application.dispatch.DispatchScenarios.PreparedScenario;
import com.routeforge.simulation.DispatchSimulation;
import com.routeforge.simulation.DispatchSimulation.Scenario;
import com.routeforge.simulation.DispatchSimulation.Snapshot;
import com.routeforge.simulation.IncidentConfig.Preset;
import com.routeforge.simulation.IncidentEngine.Type;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Drives in-memory simulations from the server's monotonic clock on demand. */
@Component
public class DispatchSessions {
    private static final int MAX_SESSIONS = 32;
    private static final long IDLE_NANOS = Duration.ofMinutes(30).toNanos();

    private final Map<UUID, LiveSimulation> sessions = new HashMap<>();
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
        sessions.values().removeIf(session -> session.expired(now));
        if (sessions.size() >= MAX_SESSIONS) {
            throw new DispatchFailure(DispatchFailure.Kind.CAPACITY,
                    "Too many Dispatch simulations are open. Close one of them and try again.");
        }
        UUID id = UUID.randomUUID();
        LiveSimulation session = new LiveSimulation(
                new DispatchSimulation(prepared.scenario(), developmentIncidentsEnabled), now);
        sessions.put(id, session);
        return new Opened(id, prepared.scenario(), session.engine.snapshot(), prepared.attribution());
    }

    public synchronized Snapshot snapshot(UUID id) {
        return current(id, nanoTime.getAsLong()).engine.snapshot();
    }

    public synchronized Snapshot command(UUID id, Command command, Integer speed, Preset preset, Long seed,
                                         Type forcedIncident) {
        if ((command == Command.SET_SPEED) != (speed != null)) {
            throw new IllegalArgumentException("Supply a speed with SET_SPEED only.");
        }
        if (command == Command.CONFIGURE_INCIDENTS) {
            if (preset == null) {
                throw new IllegalArgumentException("Choose an incident preset.");
            }
        } else if (preset != null || seed != null || forcedIncident != null) {
            throw new IllegalArgumentException("Supply incident settings with CONFIGURE_INCIDENTS only.");
        }
        long now = nanoTime.getAsLong();
        LiveSimulation session = current(id, now);
        try {
            switch (command) {
                case START -> session.engine.start();
                case PAUSE -> session.engine.pause();
                case RESUME -> session.engine.resume();
                case RESET -> session.engine.reset();
                case SET_SPEED -> session.engine.setSpeed(speed);
                case CONFIGURE_INCIDENTS -> session.engine.configureIncidents(preset, seed, forcedIncident);
                case NEW_SEED -> session.engine.newSeed();
            }
        } catch (IllegalStateException error) {
            throw new DispatchFailure(DispatchFailure.Kind.INVALID_COMMAND, error.getMessage());
        }
        session.lastTick = now;
        return session.engine.snapshot();
    }

    public synchronized void close(UUID id) {
        sessions.remove(id);
    }

    private LiveSimulation current(UUID id, long now) {
        LiveSimulation session = sessions.get(id);
        if (session == null || session.expired(now)) {
            sessions.remove(id);
            throw new DispatchFailure(DispatchFailure.Kind.NOT_FOUND,
                    "This simulation has closed or expired. Load the plan to start a new shift.");
        }
        session.tick(now);
        return session;
    }

    private static final class LiveSimulation {
        private final DispatchSimulation engine;
        private long lastSeen;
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

    public enum Command { START, PAUSE, RESUME, RESET, SET_SPEED, CONFIGURE_INCIDENTS, NEW_SEED }

    public record Opened(UUID id, Scenario scenario, Snapshot snapshot, String attribution) {}
}
