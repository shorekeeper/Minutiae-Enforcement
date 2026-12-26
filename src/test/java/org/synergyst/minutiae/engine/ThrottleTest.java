package org.synergyst.minutiae.engine;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ThrottleTest {

    @Test
    void raisedLimitKeepsTheHistoryOfTheWindow() {
        final AtomicInteger limit = new AtomicInteger(2);
        final Throttle t = new Throttle(limit::get);
        assertTrue(t.tryAcquire("a", 1_000L));
        assertTrue(t.tryAcquire("a", 2_000L));
        assertFalse(t.tryAcquire("a", 3_000L));

        limit.set(3);
        assertTrue(t.tryAcquire("a", 3_000L));
        assertFalse(t.tryAcquire("a", 4_000L));
        assertEquals(3, t.windowCount("a", 4_000L));
    }

    @Test
    void loweredLimitKeepsTheNewestFirings() {
        final AtomicInteger limit = new AtomicInteger(3);
        final Throttle t = new Throttle(limit::get);
        assertTrue(t.tryAcquire("a", 1_000L));
        assertTrue(t.tryAcquire("a", 2_000L));
        assertTrue(t.tryAcquire("a", 3_000L));

        limit.set(1);
        // The newest firing still lies in the window, so the lowered limit is already used up.
        assertFalse(t.tryAcquire("a", 4_000L));
        assertEquals(1, t.windowCount("a", 4_000L));
        assertTrue(t.tryAcquire("a", 63_500L));
    }

    @Test
    void limitBelowOneIsReadAsOne() {
        final Throttle t = new Throttle(() -> 0);
        assertTrue(t.tryAcquire("a", 1_000L));
        assertFalse(t.tryAcquire("a", 2_000L));
    }
}