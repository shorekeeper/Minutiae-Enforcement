package org.synergyst.minutiae.lang.run;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.engine.EventFacts;
import org.synergyst.minutiae.engine.EventKind;
import org.synergyst.minutiae.lang.LangFixture;
import org.synergyst.minutiae.lang.eval.Value;
import org.synergyst.minutiae.lang.plan.Planner;
import org.synergyst.minutiae.lang.plan.RulePlan;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class StaffBuiltinTest {

    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-000000000005");

    @Test
    void isStaffReadsTheEnvironment() {
        final Planner.Result res = LangFixture.plan(LangFixture.chatRule("(e) -> !is_staff(e.subject)",
                "(e) -> " + LangFixture.sanction("Measure::WARN", "Duration::Permanent")));
        assertTrue(res.ok(), () -> LangFixture.render(res.diagnostics()));
        final RulePlan plan = res.plan().automata().get("a").get(0);
        final Value e = EventAdapter.toRecord(new EventFacts(EventKind.CHAT, BOB, "Bob",
                Map.of("message", "x", "length", 1L)), plan.eventShapes()[0]);

        final LangFixture.FakeEnv env = new LangFixture.FakeEnv();
        assertTrue(res.plan().interp().applyGuard(plan.guard(), List.of(e), env));
        env.staff.add(BOB);
        assertFalse(res.plan().interp().applyGuard(plan.guard(), List.of(e), env));
    }

    @Test
    void isStaffIsAQueryAndIsRejectedInAVerdict() {
        final Planner.Result res = LangFixture.plan(LangFixture.chatRule("Guard::Always",
                "(e) -> select { is_staff(e.subject) => " + LangFixture.sanction("Measure::WARN", "Duration::Permanent")
                        + ", otherwise => " + LangFixture.sanction("Measure::WARN", "Duration::Permanent") + " }"));
        assertFalse(res.ok());
        assertTrue(LangFixture.codes(res.diagnostics()).contains("E007"));
    }
}