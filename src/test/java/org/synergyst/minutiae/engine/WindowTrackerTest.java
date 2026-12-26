package org.synergyst.minutiae.engine;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class WindowTrackerTest {

    @Test
    void admitBlocksWithinTheSpan() {
        final WindowTracker w = new WindowTracker();
        assertTrue(w.admit("k", 1_000L, 5_000L));
        assertFalse(w.admit("k", 3_000L, 5_000L));
        assertTrue(w.admit("k", 6_000L, 5_000L));
    }

    @Test
    void rejectedAttemptDoesNotExtendTheSpan() {
        final WindowTracker w = new WindowTracker();
        assertTrue(w.admit("k", 1_000L, 5_000L));
        assertFalse(w.admit("k", 5_500L, 5_000L));
        assertTrue(w.admit("k", 6_000L, 5_000L));
    }

    @Test
    void admitPartitionsAreIndependent() {
        final WindowTracker w = new WindowTracker();
        assertTrue(w.admit("a", 1_000L, 5_000L));
        assertTrue(w.admit("b", 1_500L, 5_000L));
    }

    @Test
    void runningSpanSurvivesEviction() {
        final WindowTracker w = new WindowTracker();
        w.admit("k", 1_000L, 7_200_000L);
        assertEquals(0, w.evictStale(4_000_000L, 3_600_000L));
        assertFalse(w.admit("k", 4_000_000L, 7_200_000L));
        assertEquals(1, w.evictStale(20_000_000L, 3_600_000L));
    }
}