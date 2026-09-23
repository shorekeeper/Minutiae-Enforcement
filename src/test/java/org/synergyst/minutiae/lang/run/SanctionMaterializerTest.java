package org.synergyst.minutiae.lang.run;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.annotation.RawAnnotation;
import org.synergyst.minutiae.command.parse.ParsedCommand;
import org.synergyst.minutiae.engine.EventFacts;
import org.synergyst.minutiae.engine.EventKind;
import org.synergyst.minutiae.lang.LangFixture;
import org.synergyst.minutiae.lang.eval.Value;
import org.synergyst.minutiae.lang.plan.Planner;
import org.synergyst.minutiae.lang.plan.RulePlan;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class SanctionMaterializerTest {

    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private static ParsedCommand materialize(final String sanction, final String message) {
        final Planner.Result res = LangFixture.plan(LangFixture.chatRule("Guard::Always", "(e) -> " + sanction));
        assertTrue(res.ok(), () -> LangFixture.render(res.diagnostics()));
        final RulePlan plan = res.plan().automata().get("a").get(0);
        final EventFacts facts = new EventFacts(EventKind.CHAT, BOB, "Bob",
                Map.of("message", message, "length", (long) message.length()));
        final Value.RecordV s = res.plan().interp().applyVerdict(plan.verdict(),
                List.of(EventAdapter.toRecord(facts, plan.eventShapes()[0])), new LangFixture.FakeEnv());
        return SanctionMaterializer.materialize(s, facts).command();
    }

    private static boolean has(final ParsedCommand c, final String name) {
        for (final RawAnnotation a : c.annotations()) {
            if (a.name().equals(name)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void targetIsSubjectNameWhenSubjectMatches() {
        final ParsedCommand c = materialize(LangFixture.sanction("Measure::WARN", "Duration::Permanent"), "x");
        assertEquals("Bob", c.target());
        assertTrue(has(c, "measure"));
        assertTrue(has(c, "count"));
        assertFalse(c.overrides().containsKey("duration"));
    }

    @Test
    void fixedDurationBecomesOverride() {
        final ParsedCommand c = materialize(LangFixture.sanction("Measure::MUTE", "Duration::Fixed(90m)"), "x");
        assertEquals("1h30m", c.overrides().get("duration"));
    }

    @Test
    void reasonAnnotationBecomesOverrideWithEventData() {
        final ParsedCommand c = materialize(LangFixture.sanction("Measure::WARN", "Duration::Permanent",
                "Annotation::Reason(concat(\"said: \", e.message))"), "hello there");
        assertEquals("said: hello there", c.overrides().get("reason"));
    }

    @Test
    void notifyAnnotationBecomesDirective() {
        final ParsedCommand c = materialize(LangFixture.sanction("Measure::WARN", "Duration::Permanent"), "x");
        assertTrue(has(c, "notify"));
    }
}