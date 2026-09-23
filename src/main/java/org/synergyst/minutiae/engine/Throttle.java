package org.synergyst.minutiae.engine;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sliding-window firing throttle keyed by automaton name.
 *
 * <p>Each automaton is tracked by a fixed-capacity ring of firing timestamps
 * sized to its per-minute limit. An acquire succeeds when fewer than the limit
 * of firings fall within the trailing one-minute window, in which case the
 * current timestamp is recorded; otherwise it fails without recording.
 *
 * <p>Rings are held in a concurrent map and each ring guards its own state
 * under its monitor. Event dispatch reaches this class from the server main
 * thread and from the asynchronous chat thread concurrently, so neither the
 * map nor the per-ring state may be unsynchronised. Critical sections are a
 * bounded scan over an array whose length equals the configured limit.
 */
public final class Throttle {

    private static final long WINDOW_MS = 60_000L;

    private static final class Ring {

        private final long[] stamps;
        private int count;
        private int head;

        Ring(final int capacity) {
            this.stamps = new long[capacity];
        }

        synchronized boolean tryAcquire(final long now, final int limit) {
            if (inWindow(now) >= limit) {
                return false;
            }
            stamps[head] = now;
            head = (head + 1) % stamps.length;
            if (count < stamps.length) {
                count++;
            }
            return true;
        }

        synchronized int windowCount(final long now) {
            return inWindow(now);
        }

        private int inWindow(final long now) {
            final long cutoff = now - WINDOW_MS;
            int valid = 0;
            for (int i = 0; i < count; i++) {
                final int idx = (head - count + i + stamps.length * 2) % stamps.length;
                if (stamps[idx] > cutoff) {
                    valid++;
                }
            }
            return valid;
        }
    }

    private final int limit;
    private final Map<String, Ring> rings = new ConcurrentHashMap<>(16);

    /**
     * Creates a throttle with a per-automaton per-minute limit.
     *
     * @param limit maximum firings per minute; must be positive
     */
    public Throttle(final int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("throttle limit must be >= 1");
        }
        this.limit = limit;
    }

    /**
     * Attempts to record a firing for an automaton at a given time.
     *
     * @param automaton the automaton name
     * @param now       the firing timestamp in epoch milliseconds
     * @return {@code true} when the firing was admitted, {@code false} when the
     *         window is saturated
     */
    public boolean tryAcquire(final String automaton, final long now) {
        return rings.computeIfAbsent(automaton, k -> new Ring(limit)).tryAcquire(now, limit);
    }

    /**
     * Returns the number of firings recorded for an automaton within the current
     * window.
     *
     * @param automaton the automaton name
     * @param now       the reference time
     * @return the in-window firing count
     */
    public int windowCount(final String automaton, final long now) {
        final Ring ring = rings.get(automaton);
        return ring == null ? 0 : ring.windowCount(now);
    }
}