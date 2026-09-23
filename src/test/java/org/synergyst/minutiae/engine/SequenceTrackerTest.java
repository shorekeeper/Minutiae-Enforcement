package org.synergyst.minutiae.engine;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.synergyst.minutiae.engine.SequenceTracker.Transition.*;

final class SequenceTrackerTest {

    private static final EventFacts CHAT = new EventFacts(EventKind.CHAT, null, "x", Map.of());
    private static final EventFacts BREAK = new EventFacts(EventKind.BREAK, null, "x", Map.of());

    private static final SequenceTracker.StepMatcher BY_KIND = (step, facts) ->
            (step == 0 && facts.kind() == EventKind.CHAT)
                    || (step == 1 && facts.kind() == EventKind.BREAK);

    @Test
    void advancesAndCompletesInOrder() {
        final SequenceTracker t = new SequenceTracker();
        assertEquals(ADVANCED, t.advance("k", 2, 10_000L, CHAT, BY_KIND, 1_000L));
        assertEquals(1, t.stepOf("k"));
        assertEquals(COMPLETED, t.advance("k", 2, 10_000L, BREAK, BY_KIND, 2_000L));
        assertEquals(0, t.stepOf("k"));
    }

    @Test
    void nonParticipatingEventIsIdle() {
        final SequenceTracker t = new SequenceTracker();
        assertEquals(IDLE, t.advance("k", 2, 10_000L, BREAK, BY_KIND, 1_000L));
        assertEquals(0, t.stepOf("k"));
    }

    @Test
    void firstStepEventReanchorsPartial() {
        final SequenceTracker t = new SequenceTracker();
        t.advance("k", 2, 10_000L, CHAT, BY_KIND, 1_000L);
        assertEquals(RESTARTED, t.advance("k", 2, 10_000L, CHAT, BY_KIND, 2_000L));
        assertEquals(1, t.stepOf("k"));
    }

    @Test
    void stalePartialNeverCompletes() {
        final SequenceTracker t = new SequenceTracker();
        t.advance("k", 2, 1_000L, CHAT, BY_KIND, 1_000L);
        assertEquals(IDLE, t.advance("k", 2, 1_000L, BREAK, BY_KIND, 5_000L));
        assertEquals(0, t.stepOf("k"));
    }

    @Test
    void partitionsAreIndependent() {
        final SequenceTracker t = new SequenceTracker();
        t.advance("a", 2, 10_000L, CHAT, BY_KIND, 1_000L);
        assertEquals(IDLE, t.advance("b", 2, 10_000L, BREAK, BY_KIND, 1_500L));
        assertEquals(COMPLETED, t.advance("a", 2, 10_000L, BREAK, BY_KIND, 2_000L));
    }

    @Test
    void evictionDropsIdleAndStalePartitions() {
        final SequenceTracker t = new SequenceTracker();
        t.advance("old", 2, 10_000L, CHAT, BY_KIND, 1_000L);
        t.advance("new", 2, 10_000L, CHAT, BY_KIND, 90_000L);
        assertEquals(1, t.evictStale(100_000L, 50_000L));
        assertEquals(1, t.size());
    }
}