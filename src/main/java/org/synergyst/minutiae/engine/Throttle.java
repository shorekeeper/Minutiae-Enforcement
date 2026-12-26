package org.synergyst.minutiae.engine;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;

/**
 * Sliding-window firing throttle keyed by automaton name.
 *
 * <p>Each automaton is tracked by a ring of firing timestamps sized to the per-minute limit. An acquire succeeds when fewer than the limit of firings fall within the trailing one-minute window, in which case the current timestamp is recorded; otherwise it fails without recording.
 *
 * <p>The limit is read on every acquire. When it differs from the size of a ring, the ring is resized in place and keeps its most recent timestamps, so a change of the limit neither forgets the firings of the running window nor admits a burst.
 *
 * <p>Rings are held in a concurrent map and each ring guards its own state under its monitor. Event dispatch reaches this class from the server main thread and from the asynchronous chat thread concurrently, so neither the map nor the per-ring state may be unsynchronised. Critical sections are a bounded scan over an array whose length equals the limit.
 */
public final class Throttle {

    private static final long WINDOW_MS = 60_000L;

    private static final class Ring {

        private long[] stamps;
        private int count;
        private int head;

        Ring(final int capacity) {
            this.stamps = new long[capacity];
        }

        synchronized boolean tryAcquire(final long now, final int limit) {
            if (stamps.length != limit) {
                resize(limit);
            }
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

        /** Moves the newest timestamps into an array of another capacity, oldest first, so the ring order is kept. */
        private void resize(final int capacity) {
            final long[] next = new long[capacity];
            final int kept = Math.min(count, capacity);
            for (int i = 0; i < kept; i++) {
                next[i] = stamps[(head - kept + i + stamps.length * 2) % stamps.length];
            }
            stamps = next;
            count = kept;
            // A full ring overwrites its oldest entry next, which the copy placed at index zero.
            head = kept % capacity;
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

    private final IntSupplier limit;
    private final Map<String, Ring> rings = new ConcurrentHashMap<>(16);

    /**
     * Creates a throttle with a constant per-automaton per-minute limit.
     *
     * @param limit maximum firings per minute; must be positive
     */
    public Throttle(final int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("throttle limit must be >= 1");
        }
        this.limit = () -> limit;
    }

    /**
     * Creates a throttle whose per-automaton per-minute limit is read on every acquire.
     *
     * @param limit supplies the maximum firings per minute; a value below one is read as one
     */
    public Throttle(final IntSupplier limit) {
        this.limit = Objects.requireNonNull(limit, "limit");
    }

    /**
     * Attempts to record a firing for an automaton at a given time.
     *
     * @param automaton the automaton name
     * @param now       the firing timestamp in epoch milliseconds
     * @return {@code true} when the firing was admitted, {@code false} when the window is saturated
     */
    public boolean tryAcquire(final String automaton, final long now) {
        final int cap = Math.max(1, limit.getAsInt());
        return rings.computeIfAbsent(automaton, k -> new Ring(cap)).tryAcquire(now, cap);
    }

    /**
     * Returns the number of firings recorded for an automaton within the current window.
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