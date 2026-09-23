package org.synergyst.minutiae.engine;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Sliding-window recurrence tracker keyed by an opaque partition string.
 *
 * <p>Each partition is tracked by a fixed-capacity ring of occurrence
 * timestamps sized to its required recurrence count. Recording an occurrence
 * pushes the current timestamp, overwriting the oldest when the ring is full,
 * so the ring always retains the most recent {@code count} timestamps. The
 * window triggers when all {@code count} retained timestamps fall within the
 * trailing span; on triggering, the ring is cleared so that recurrence must
 * re-accrue from zero, bounding the firing rate a sustained event stream can
 * induce.
 *
 * <p>Partitions are held in a concurrent map and each ring guards its own
 * state under its monitor. Records arrive from the server main thread and from
 * the asynchronous chat thread concurrently.
 *
 * <p>Idle partitions are reclaimed by an amortised sweep triggered from within
 * {@link #record} on a lock-free counter, requiring no external scheduler.
 */
public final class WindowTracker {

    private static final int SWEEP_EVERY = 1024;
    private static final long IDLE_MS = 3_600_000L;

    private static final class Ring {

        private final long[] stamps;
        private int count;
        private int head;

        Ring(final int capacity) {
            this.stamps = new long[capacity];
        }

        synchronized boolean record(final long now, final int count, final long withinMs) {
            stamps[head] = now;
            head = (head + 1) % stamps.length;
            if (this.count < stamps.length) {
                this.count++;
            }
            if (this.count < count) {
                return false;
            }
            if (inWindow(now, withinMs) >= count) {
                this.count = 0;
                this.head = 0;
                return true;
            }
            return false;
        }

        synchronized int windowCount(final long now, final long withinMs) {
            return inWindow(now, withinMs);
        }

        synchronized boolean idle(final long horizon) {
            if (count == 0) {
                return true;
            }
            return stamps[(head - 1 + stamps.length) % stamps.length] < horizon;
        }

        private int inWindow(final long now, final long withinMs) {
            final long cutoff = now - withinMs;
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

    private final Map<String, Ring> partitions = new ConcurrentHashMap<>(64);
    private final AtomicInteger opCounter = new AtomicInteger();

    /**
     * Records an occurrence against a partition and reports whether the window
     * triggers.
     *
     * @param key      the partition key
     * @param now      the occurrence timestamp in epoch milliseconds
     * @param count    the required recurrence count; must be positive
     * @param withinMs the trailing span in milliseconds
     * @return {@code true} when the recurrence threshold is met within the span,
     *         in which case the partition is reset
     */
    public boolean record(final String key, final long now, final int count, final long withinMs) {
        maybeSweep(now);
        return partitions.computeIfAbsent(key, k -> new Ring(count)).record(now, count, withinMs);
    }

    /**
     * Evicts partitions whose most recent occurrence predates the idle horizon.
     *
     * @param now      the reference time in epoch milliseconds
     * @param maxAgeMs the idle horizon in milliseconds
     * @return the number of partitions evicted
     */
    public int evictStale(final long now, final long maxAgeMs) {
        final long horizon = now - maxAgeMs;
        int evicted = 0;
        final Iterator<Map.Entry<String, Ring>> it = partitions.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().idle(horizon)) {
                it.remove();
                evicted++;
            }
        }
        return evicted;
    }

    /**
     * Returns the number of in-window occurrences retained for a partition.
     *
     * @param key      the partition key
     * @param now      the reference time
     * @param withinMs the trailing span
     * @return the retained in-window occurrence count
     */
    public int windowCount(final String key, final long now, final long withinMs) {
        final Ring ring = partitions.get(key);
        return ring == null ? 0 : ring.windowCount(now, withinMs);
    }

    /** Returns the number of tracked partitions. */
    public int size() {
        return partitions.size();
    }

    private void maybeSweep(final long now) {
        if (opCounter.incrementAndGet() % SWEEP_EVERY == 0) {
            evictStale(now, IDLE_MS);
        }
    }
}