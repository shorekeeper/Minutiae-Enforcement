package org.synergyst.minutiae.engine;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Partial-match tracker for ordered event sequences, keyed by an opaque partition string.
 *
 * <p>Each partition holds a single running partial match: the index of the next expected step and the timestamp at which the current partial began. An incoming event that matches the expected step and falls within the span of the partial advances the match; reaching the final step fires the sequence and resets the partition. A partial that has aged beyond the span is discarded before matching, so a stale partial never fires. An event that does not advance the expected step but matches the first step restarts the partial.
 *
 * <p>Step matching is supplied by the caller through {@link StepMatcher}. A matcher must not throw; a matcher that would fail must report a non-match. The matcher is invoked while the partition monitor is held, so a matcher must not acquire further locks.
 *
 * <p>Partitions are held in a concurrent map and each progress record guards its own state under its monitor. Advances arrive from the server main thread and from the asynchronous chat thread concurrently; a sequence rule indexed under two event kinds is advanced from both.
 *
 * <p>{@link #advance} returns the observed transition alongside the firing verdict, so the caller synchronises its own per-partition state without a second, racy read of the step index.
 */
public final class SequenceTracker {

    /**
     * Predicate deciding whether an incoming event satisfies the step at a given index of the tracked sequence.
     */
    @FunctionalInterface
    public interface StepMatcher {

        /**
         * Tests the step at an index against the incoming event.
         *
         * @param stepIndex zero-based step index
         * @param facts     the incoming event facts
         * @return {@code true} when the step is satisfied
         */
        boolean matches(int stepIndex, EventFacts facts);
    }

    /** Observed effect of one advance attempt. */
    public enum Transition {

        /** The event did not participate in the partial match. */
        IDLE,

        /** The event advanced the partial match by one step. */
        ADVANCED,

        /** The event re-anchored the partial match at the first step. */
        RESTARTED,

        /** The event completed the sequence; the partition was reset. */
        COMPLETED
    }

    private static final int SWEEP_EVERY = 1024;
    private static final long IDLE_MS = 3_600_000L;

    private static final class Progress {

        private int step;
        private long start;

        synchronized Transition advance(final int stepCount, final long withinMs,
                                        final EventFacts facts, final StepMatcher matcher,
                                        final long now) {
            // A step index at or past the step count belongs to an earlier, longer definition of the sequence under the same key; the partial is discarded rather than matched out of range.
            if (step >= stepCount || (step > 0 && now - start > withinMs)) {
                step = 0;
            }
            if (matcher.matches(step, facts)) {
                if (step == 0) {
                    start = now;
                }
                step++;
                if (step == stepCount) {
                    step = 0;
                    return Transition.COMPLETED;
                }
                return Transition.ADVANCED;
            }
            if (step > 0 && matcher.matches(0, facts)) {
                start = now;
                step = 1;
                return Transition.RESTARTED;
            }
            return Transition.IDLE;
        }

        synchronized int step() {
            return step;
        }

        synchronized boolean idle(final long horizon) {
            return step == 0 || start < horizon;
        }
    }

    private final Map<String, Progress> partitions = new ConcurrentHashMap<>(64);
    private final AtomicInteger opCounter = new AtomicInteger();

    /**
     * Advances the partial match for a partition against an incoming event.
     *
     * @param key       the partition key
     * @param stepCount the number of steps in the sequence, at least two
     * @param withinMs  the completion span in milliseconds
     * @param facts     the incoming event facts
     * @param matcher   the step matcher
     * @param now       the event timestamp in epoch milliseconds
     * @return the observed transition
     */
    public Transition advance(final String key, final int stepCount, final long withinMs,
                              final EventFacts facts, final StepMatcher matcher, final long now) {
        maybeSweep(now);
        return partitions.computeIfAbsent(key, k -> new Progress())
                .advance(stepCount, withinMs, facts, matcher, now);
    }

    /**
     * Evicts partitions whose partial match began before the idle horizon.
     *
     * @param now      the reference time
     * @param maxAgeMs the idle horizon in milliseconds
     * @return the number of partitions evicted
     */
    public int evictStale(final long now, final long maxAgeMs) {
        final long horizon = now - maxAgeMs;
        int evicted = 0;
        final Iterator<Map.Entry<String, Progress>> it = partitions.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().idle(horizon)) {
                it.remove();
                evicted++;
            }
        }
        return evicted;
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

    /**
     * Returns the index of the next expected step for a partition.
     *
     * @param key the partition key
     * @return the step index, or zero when no partial is recorded
     */
    public int stepOf(final String key) {
        final Progress p = partitions.get(key);
        return p == null ? 0 : p.step();
    }

    private void maybeSweep(final long now) {
        if (opCounter.incrementAndGet() % SWEEP_EVERY == 0) {
            evictStale(now, IDLE_MS);
        }
    }
}