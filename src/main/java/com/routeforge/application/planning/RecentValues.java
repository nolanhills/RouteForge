package com.routeforge.application.planning;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Process-local, bounded storage. Reads never extend the lifetime of an entry. */
final class RecentValues<K, V> {
    private final int capacity;
    private final Duration lifetime;
    private final Clock clock;
    private final Map<K, Entry<V>> entries = new LinkedHashMap<>();

    RecentValues(int capacity, Duration lifetime, Clock clock) {
        this.capacity = capacity;
        this.lifetime = lifetime;
        this.clock = clock;
    }

    synchronized void put(K key, V value) {
        Instant now = clock.instant();
        entries.values().removeIf(entry -> !entry.expiresAt().isAfter(now));
        entries.remove(key);
        entries.put(key, new Entry<>(value, now.plus(lifetime)));
        if (entries.size() > capacity) {
            entries.remove(entries.keySet().iterator().next());
        }
    }

    synchronized V get(K key) {
        Entry<V> entry = entries.get(key);
        if (entry == null) {
            return null;
        }
        if (!entry.expiresAt().isAfter(clock.instant())) {
            entries.remove(key);
            return null;
        }
        return entry.value();
    }

    synchronized V consume(K key) {
        V value = get(key);
        entries.remove(key);
        return value;
    }

    private record Entry<V>(V value, Instant expiresAt) {}
}
