package org.synergyst.minutiae.dispatch;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.engine.Throttle;
import org.synergyst.minutiae.engine.WindowTracker;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises the gating primitives the dispatch engine composes. The engine
 * itself is wired against the executor graph and is verified through the
 * simulation command; its per-automaton throttle and recurrence window are
 * unit-tested here in isolation.
 */
final class DispatchEngineTest {

    @Test
    void throttleAdmitsUpToLimitPerWindow() {
        final Throttle t = new Throttle(2);
        assertTrue(t.tryAcquire("a", 1_000L));
        assertTrue(t.tryAcquire("a", 2_000L));
        assertFalse(t.tryAcquire("a", 3_000L));
        assertEquals(2, t.windowCount("a", 3_000L));
        assertTrue(t.tryAcquire("a", 62_000L));
    }

    @Test
    void throttleIsPerAutomaton() {
        final Throttle t = new Throttle(1);
        assertTrue(t.tryAcquire("a", 1_000L));
        assertTrue(t.tryAcquire("b", 1_000L));
        assertFalse(t.tryAcquire("a", 1_500L));
    }

    @Test
    void windowFiresOnThresholdWithinSpanAndResets() {
        final WindowTracker w = new WindowTracker();
        assertFalse(w.record("k", 1_000L, 3, 10_000L));
        assertFalse(w.record("k", 2_000L, 3, 10_000L));
        assertTrue(w.record("k", 3_000L, 3, 10_000L));
        assertEquals(0, w.windowCount("k", 3_000L, 10_000L));
        assertFalse(w.record("k", 4_000L, 3, 10_000L));
    }

    @Test
    void windowIgnoresOccurrencesOutsideSpan() {
        final WindowTracker w = new WindowTracker();
        w.record("k", 1_000L, 3, 5_000L);
        w.record("k", 2_000L, 3, 5_000L);
        assertFalse(w.record("k", 20_000L, 3, 5_000L));
        assertEquals(1, w.windowCount("k", 20_000L, 5_000L));
    }

    @Test
    void windowPartitionsAreIndependent() {
        final WindowTracker w = new WindowTracker();
        w.record("a", 1_000L, 2, 10_000L);
        assertFalse(w.record("b", 1_500L, 2, 10_000L));
        assertTrue(w.record("a", 2_000L, 2, 10_000L));
    }

    @Test
    void windowEvictionDropsIdlePartitions() {
        final WindowTracker w = new WindowTracker();
        w.record("old", 1_000L, 5, 10_000L);
        w.record("new", 95_000L, 5, 10_000L);
        assertEquals(1, w.evictStale(100_000L, 50_000L));
        assertEquals(1, w.size());
    }
}