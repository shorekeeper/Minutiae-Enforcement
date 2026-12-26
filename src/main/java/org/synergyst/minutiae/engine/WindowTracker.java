package org.synergyst.minutiae.engine;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Sliding-window occurrence tracker keyed by an opaque partition string.
 *
 * <p>Each partition is tracked by a fixed-capacity ring of occurrence timestamps. The tracker serves two disciplines over that ring. {@link #record} is the recurrence discipline: the ring is sized to the required count, retains the most recent timestamps, and triggers when all of them fall within the trailing span; on triggering the ring is cleared so that recurrence must re-accrue from zero, bounding the firing rate a sustained event stream can induce. {@link #admit} is the rate-limit discipline: an occurrence is admitted only when no admitted occurrence lies within the trailing span, and a rejected occurrence leaves the ring untouched.
 *
 * <p>A partition key is used under one discipline only; the dispatch engine derives keys per rule, and a rule has one trigger.
 *
 * <p>Partitions are held in a concurrent map and each ring guards its own state under its monitor. Calls arrive from the server main thread and from the asynchronous chat thread concurrently.
 *
 * <p>Idle partitions are reclaimed by an amortised sweep triggered from within the two entry points on a lock-free counter, requiring no external scheduler. A partition is never reclaimed while the span of its latest occurrence is still running, so a span longer than the idle horizon keeps its state.
 */
public final class WindowTracker {

    private static final int SWEEP_EVERY = 1024;
    private static final long IDLE_MS = 3_600_000L;

    private static final class Ring {

        private final long[] stamps;
        private int count;
        private int head;
        private long heldUntil;

        Ring(final int capacity) {
            this.stamps = new long[capacity];
        }

        synchronized boolean record(final long now, final int count, final long withinMs) {
            push(now);
            heldUntil = now + withinMs;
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

        synchronized boolean admit(final long now, final long everyMs) {
            if (count > 0 && now - newest() < everyMs) {
                return false;
            }
            push(now);
            heldUntil = now + everyMs;
            return true;
        }

        synchronized int windowCount(final long now, final long withinMs) {
            return inWindow(now, withinMs);
        }

        synchronized boolean idle(final long now, final long maxAgeMs) {
            if (count == 0) {
                return true;
            }
            return heldUntil <= now && newest() < now - maxAgeMs;
        }

        int capacity() {
            return stamps.length;
        }

        private void push(final long now) {
            stamps[head] = now;
            head = (head + 1) % stamps.length;
            if (count < stamps.length) {
                count++;
            }
        }

        private long newest() {
            return stamps[(head - 1 + stamps.length) % stamps.length];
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
     * Records an occurrence against a partition and reports whether the window triggers.
     *
     * @param key      the partition key
     * @param now      the occurrence timestamp in epoch milliseconds
     * @param count    the required recurrence count; must be positive
     * @param withinMs the trailing span in milliseconds
     * @return {@code true} when the recurrence threshold is met within the span, in which case the partition is reset
     */
    public boolean record(final String key, final long now, final int count, final long withinMs) {
        maybeSweep(now);
        Ring ring = partitions.computeIfAbsent(key, k -> new Ring(count));
        // A ring sized for another count belongs to an earlier definition of the rule under the same key. It cannot hold the new threshold, so recurrence restarts on a ring of the right size.
        if (ring.capacity() != count) {
            ring = new Ring(count);
            partitions.put(key, ring);
        }
        return ring.record(now, count, withinMs);
    }

    /**
     * Admits an occurrence when the partition has had no admitted occurrence within the trailing span.
     *
     * <p>An admitted occurrence starts a new span. A rejected occurrence is not recorded and does not extend the running span, so a steady stream of attempts is admitted once per span rather than never.
     *
     * @param key     the partition key
     * @param now     the occurrence timestamp in epoch milliseconds
     * @param everyMs the minimum distance between two admitted occurrences in milliseconds
     * @return {@code true} when the occurrence is admitted
     */
    public boolean admit(final String key, final long now, final long everyMs) {
        maybeSweep(now);
        return partitions.computeIfAbsent(key, k -> new Ring(1)).admit(now, everyMs);
    }

    /**
     * Evicts partitions whose most recent occurrence predates the idle horizon and whose span has run out.
     *
     * @param now      the reference time in epoch milliseconds
     * @param maxAgeMs the idle horizon in milliseconds
     * @return the number of partitions evicted
     */
    public int evictStale(final long now, final long maxAgeMs) {
        int evicted = 0;
        final Iterator<Map.Entry<String, Ring>> it = partitions.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().idle(now, maxAgeMs)) {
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

    /**
     * Evicts every partition whose key satisfies a predicate.
     *
     * @param dropped decides, per partition key, whether the partition is evicted
     * @return the number of partitions evicted
     */
    public int evictWhere(final java.util.function.Predicate<String> dropped) {
        int evicted = 0;
        final Iterator<String> it = partitions.keySet().iterator();
        while (it.hasNext()) {
            if (dropped.test(it.next())) {
                it.remove();
                evicted++;
            }
        }
        return evicted;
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