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

import static org.junit.jupiter.api.Assertions.*;

final class InterpTest {

    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private static RulePlan rule(final Planner.Result res) {
        assertTrue(res.ok(), () -> LangFixture.render(res.diagnostics()));
        return res.plan().automata().get("a").get(0);
    }

    private static Value chat(final RulePlan plan, final String message) {
        final EventFacts facts = new EventFacts(EventKind.CHAT, BOB, "Bob",
                Map.of("message", message, "length", (long) message.length()));
        return EventAdapter.toRecord(facts, plan.eventShapes()[0]);
    }

    @Test
    void whereBindingInGuardReachesEnvironment() {
        final Planner.Result res = LangFixture.plan(LangFixture.chatRule(
                "(e) -> p >= 2 where { p = precedent(e.subject, P.2.1) }",
                "(e) -> " + LangFixture.sanction("Measure::WARN", "Duration::Permanent")));
        final RulePlan plan = rule(res);
        final Interp interp = res.plan().interp();
        final Value e = chat(plan, "hi");

        assertFalse(interp.applyGuard(plan.guard(), List.of(e), new LangFixture.FakeEnv()));
        assertTrue(interp.applyGuard(plan.guard(), List.of(e),
                new LangFixture.FakeEnv().precedent(BOB, "P.2.1", 2)));
    }

    @Test
    void selectInVerdictChoosesMeasureByEventField() {
        final Planner.Result res = LangFixture.plan(LangFixture.chatRule(
                "Guard::Always",
                "(e) -> select {"
                        + " e.length > 100 => " + LangFixture.sanction("Measure::MUTE", "Duration::Fixed(1h)") + ","
                        + " otherwise => " + LangFixture.sanction("Measure::WARN", "Duration::Permanent")
                        + " }"));
        final RulePlan plan = rule(res);
        final Interp interp = res.plan().interp();
        final LangFixture.FakeEnv env = new LangFixture.FakeEnv();

        final Value.RecordV short_ = interp.applyVerdict(plan.verdict(), List.of(chat(plan, "x")), env);
        assertEquals("WARN", ((Value.VariantV) short_.field("measure")).ctor());

        final Value.RecordV long_ = interp.applyVerdict(plan.verdict(),
                List.of(chat(plan, "x".repeat(150))), env);
        assertEquals("MUTE", ((Value.VariantV) long_.field("measure")).ctor());
    }

    @Test
    void reasonIsBuiltFromEventData() {
        final Planner.Result res = LangFixture.plan(LangFixture.chatRule(
                "Guard::Always",
                "(e) -> " + LangFixture.sanction("Measure::WARN", "Duration::Permanent",
                        "Annotation::Reason(concat(\"length \", text(e.length)))")));
        final RulePlan plan = rule(res);
        final Value.RecordV s = res.plan().interp().applyVerdict(plan.verdict(),
                List.of(chat(plan, "hello")), new LangFixture.FakeEnv());
        final Value.VariantV reason = (Value.VariantV) ((Value.ListV) s.field("annotations")).items().get(0);
        assertEquals("length 5", ((Value.TextV) reason.field(0)).value());
    }

    @Test
    void rangeSpecialisationSelectsBody() {
        final String templates = "template<Int N> guard g = (e) -> false;"
                + " template<> guard g<1..5> = (e) -> true;";
        final Planner.Result in = LangFixture.plan(templates + LangFixture.chatRule(
                "g<3>", "(e) -> " + LangFixture.sanction("Measure::WARN", "Duration::Permanent")));
        final Planner.Result out = LangFixture.plan(templates + LangFixture.chatRule(
                "g<9>", "(e) -> " + LangFixture.sanction("Measure::WARN", "Duration::Permanent")));
        final LangFixture.FakeEnv env = new LangFixture.FakeEnv();
        assertTrue(in.plan().interp().applyGuard(rule(in).guard(), List.of(chat(rule(in), "x")), env));
        assertFalse(out.plan().interp().applyGuard(rule(out).guard(), List.of(chat(rule(out), "x")), env));
    }

    @Test
    void listTemplateParameterIsMemoisedAndApplied() {
        final Planner.Result res = LangFixture.plan(
                "template<Text[] TS> guard g = (e) -> contains(TS, e.subject_name);"
                        + LangFixture.chatRule("g<{\"Al\", \"Bob\"}>",
                        "(e) -> " + LangFixture.sanction("Measure::WARN", "Duration::Permanent")));
        final RulePlan plan = rule(res);
        assertTrue(res.plan().interp().applyGuard(plan.guard(), List.of(chat(plan, "x")),
                new LangFixture.FakeEnv()));
    }

    @Test
    void guardFaultRaisesFailure() {
        final Planner.Result res = LangFixture.plan(LangFixture.chatRule(
                "(e) -> e.length % 0 == 1",
                "(e) -> " + LangFixture.sanction("Measure::WARN", "Duration::Permanent")));
        final RulePlan plan = rule(res);
        assertThrows(Interp.Failure.class, () -> res.plan().interp()
                .applyGuard(plan.guard(), List.of(chat(plan, "x")), new LangFixture.FakeEnv()));
    }

    @Test
    void guardedMatchArmObservesEnvironment() {
        final Planner.Result res = LangFixture.plan(LangFixture.chatRule(
                "(e) -> match (e.length) { 1..3 where is_online(e.subject) => true, _ => false }",
                "(e) -> " + LangFixture.sanction("Measure::WARN", "Duration::Permanent")));
        final RulePlan plan = rule(res);
        final LangFixture.FakeEnv env = new LangFixture.FakeEnv();
        assertFalse(res.plan().interp().applyGuard(plan.guard(), List.of(chat(plan, "hi")), env));
        env.online.add(BOB);
        assertTrue(res.plan().interp().applyGuard(plan.guard(), List.of(chat(plan, "hi")), env));
    }
}