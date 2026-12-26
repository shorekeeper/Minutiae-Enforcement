package org.synergyst.minutiae.lang.plan;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.engine.EventKind;
import org.synergyst.minutiae.lang.LangFixture;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class DispatchSurfaceTest {

    private static String rule(final String header, final String trigger, final String guard) {
        return header + " { condition { trigger = " + trigger + "; guard = " + guard + "; } => verdict = (e) -> "
                + LangFixture.sanction("Measure::WARN", "Duration::Permanent") + "; }\n";
    }

    private static Planner.Result planned(final String src) {
        final Planner.Result res = LangFixture.plan(src);
        assertTrue(res.ok(), () -> LangFixture.render(res.diagnostics()));
        return res;
    }

    @Test
    void cooledTriggerLowersToItsSpan() {
        final Planner.Result res = planned(rule("rule<Chat> r", "Trigger::Cooled { .every = 30s }", "Guard::Always")
                + "automaton a { use r; }");
        final TriggerPlan.Cooled cooled = assertInstanceOf(TriggerPlan.Cooled.class,
                res.plan().automata().get("a").get(0).trigger());
        assertEquals(30_000L, cooled.everyMs());
    }

    @Test
    void cooledTriggerRequiresPositiveSpan() {
        final Planner.Result res = LangFixture.plan(rule("rule<Chat> r", "Trigger::Cooled(0s)", "Guard::Always")
                + "automaton a { use r; }");
        assertTrue(LangFixture.codes(res.diagnostics()).contains("V001"));
    }

    @Test
    void priorityAndExclusivityReachThePlan() {
        final Planner.Result res = planned(rule("rule<Chat> r exclusive", "Trigger::Atomic", "Guard::Always")
                + rule("rule<Chat> s", "Trigger::Atomic", "Guard::Always")
                + "automaton a { priority 7; use r; use s; } automaton b { use s; }");
        assertTrue(res.plan().automata().get("a").get(0).exclusive());
        assertFalse(res.plan().automata().get("a").get(1).exclusive());
        assertEquals(7, res.plan().priorities().get("a").intValue());
        assertEquals(0, res.plan().priorities().get("b").intValue());
    }

    @Test
    void extendedEventsExposeTheirFields() {
        final Planner.Result res = planned(
                rule("rule<Book> r", "Trigger::Atomic", "(e) -> e.pages > 50 && length(e.title) > 0")
                        + rule("rule<Command> c", "Trigger::Atomic", "(e) -> e.command == \"op\"")
                        + rule("rule<Death> d", "Trigger::Atomic", "(e) -> e.killer != \"\" && e.cause == \"VOID\"")
                        + rule("rule<Quit> q", "Trigger::Atomic", "Guard::Always")
                        + "automaton a { use r; use c; use d; use q; }");
        final List<RulePlan> plans = res.plan().automata().get("a");
        assertEquals(EventKind.BOOK, plans.get(0).primaryKind());
        assertEquals(EventKind.COMMAND, plans.get(1).primaryKind());
        assertEquals(EventKind.DEATH, plans.get(2).primaryKind());
        assertEquals(EventKind.QUIT, plans.get(3).primaryKind());
    }

    @Test
    void hazardousLiteralPatternReportsR010() {
        final Planner.Result res = LangFixture.plan(
                rule("rule<Chat> r", "Trigger::Atomic", "(e) -> e.message ~ \"(a+)+\"") + "automaton a { use r; }");
        assertTrue(LangFixture.codes(res.diagnostics()).contains("R010"));
        assertFalse(res.ok());
    }

    @Test
    void templateBodiesAreVerified() {
        final Planner.Result res = LangFixture.plan(
                "template<Int N> guard g = (e) -> precedent(e.subject, P.9.9) > N;\n"
                        + rule("rule<Chat> r", "Trigger::Atomic", "(e) -> g<1>(e)") + "automaton a { use r; }");
        assertTrue(LangFixture.codes(res.diagnostics()).contains("R001"));
    }
}