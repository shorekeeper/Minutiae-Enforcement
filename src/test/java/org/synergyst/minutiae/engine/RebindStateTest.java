package org.synergyst.minutiae.engine;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.storage.ArmingRow;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class RebindStateTest {

    private static final EventFacts CHAT = new EventFacts(EventKind.CHAT, null, "x", Map.of());

    @Test
    void windowRestartsWhenTheRequiredCountChanges() {
        final WindowTracker w = new WindowTracker();
        w.record("k", 1_000L, 3, 10_000L);
        w.record("k", 2_000L, 3, 10_000L);
        assertFalse(w.record("k", 3_000L, 2, 10_000L));
        assertTrue(w.record("k", 4_000L, 2, 10_000L));
    }

    @Test
    void windowEvictsByKeyPredicate() {
        final WindowTracker w = new WindowTracker();
        w.record("a|r|x", 1_000L, 3, 10_000L);
        w.record("b|r|x", 1_000L, 3, 10_000L);
        assertEquals(1, w.evictWhere(key -> key.startsWith("a|")));
        assertEquals(1, w.size());
    }

    @Test
    void sequenceDiscardsAPartialBeyondTheStepCount() {
        final SequenceTracker t = new SequenceTracker();
        final SequenceTracker.StepMatcher chatOnly = (step, facts) -> step < 2;
        t.advance("k", 3, 10_000L, CHAT, chatOnly, 1_000L);
        t.advance("k", 3, 10_000L, CHAT, chatOnly, 2_000L);
        assertEquals(2, t.stepOf("k"));
        assertEquals(SequenceTracker.Transition.ADVANCED, t.advance("k", 2, 10_000L, CHAT, chatOnly, 3_000L));
        assertEquals(1, t.stepOf("k"));
    }

    @Test
    void sequenceEvictsByKeyPredicate() {
        final SequenceTracker t = new SequenceTracker();
        t.advance("a|r|x", 2, 10_000L, CHAT, (step, facts) -> true, 1_000L);
        t.advance("b|r|x", 2, 10_000L, CHAT, (step, facts) -> true, 1_000L);
        assertEquals(1, t.evictWhere(key -> key.startsWith("b|")));
        assertEquals(1, t.size());
    }

    @Test
    void overlayTakesPrecedenceOverConfigurationInBothDirections() {
        final SafetyConfig unarmed = SafetyConfig.from(null);
        assertFalse(unarmed.isArmed("a"));
        unarmed.overlay().set("a", true);
        assertTrue(unarmed.isArmed("a"));

        final SafetyConfig global = new SafetyConfig(true, Set.of(), 30, 0L,
                new SystemActor("SYSTEM", Set.of(), false), new ArmingOverlay());
        assertTrue(global.isArmed("a"));
        global.overlay().set("a", false);
        assertFalse(global.isArmed("a"));
    }

    @Test
    void overlayReplaceDropsStaleDecisions() {
        final ArmingOverlay overlay = new ArmingOverlay();
        overlay.set("a", true);
        overlay.replace(List.of(new ArmingRow("b", true, "staff", 1L)));
        assertNull(overlay.get("a"));
        assertEquals(Boolean.TRUE, overlay.get("b"));
    }
}