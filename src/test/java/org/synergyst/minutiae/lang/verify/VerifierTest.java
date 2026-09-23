package org.synergyst.minutiae.lang.verify;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.lang.LangFixture;
import org.synergyst.minutiae.lang.plan.Planner;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class VerifierTest {

    private static List<String> codes(final String src) {
        final Planner.Result res = LangFixture.plan(src);
        return LangFixture.codes(res.diagnostics());
    }

    @Test
    void unknownCitedRuleInVerdictReportsR001() {
        assertTrue(codes(LangFixture.chatRule("Guard::Always",
                "(e) -> " + LangFixture.sanction("Measure::WARN", "Duration::Permanent")
                        .replace("P.2.1", "P.9.9"))).contains("R001"));
    }

    @Test
    void unknownRuleInsideSelectIsReached() {
        assertTrue(codes(LangFixture.chatRule("Guard::Always",
                "(e) -> select { true => " + LangFixture.sanction("Measure::WARN", "Duration::Permanent")
                        .replace("P.2.1", "P.9.9") + ", otherwise => "
                        + LangFixture.sanction("Measure::WARN", "Duration::Permanent") + " }"))
                .contains("R001"));
    }

    @Test
    void unknownRuleInWhereBindingIsReached() {
        assertTrue(codes(LangFixture.chatRule(
                "(e) -> p > 0 where { p = precedent(e.subject, P.9.9) }",
                "(e) -> " + LangFixture.sanction("Measure::WARN", "Duration::Permanent")))
                .contains("R001"));
    }

    @Test
    void temporalMeasureRequiresFixedDuration() {
        final String src = "schema Row { Text key; } matrix<Row> rows { row(\"k\"); }"
                + " transform<Row -> Layout> mk = (r) -> "
                + LangFixture.layout("r.key", "Measure::MUTE", "Duration::Permanent",
                "Escalation::None", "{}") + "; expand mk(rows);";
        assertTrue(codes(src).contains("R002"));
    }

    @Test
    void permanentRungMustBeLast() {
        final String src = "schema Row { Text key; } matrix<Row> rows { row(\"k\"); }"
                + " transform<Row -> Layout> mk = (r) -> "
                + LangFixture.layout("r.key", "Measure::MUTE", "Duration::Fixed(1h)",
                "Escalation::Steps({ Duration::Permanent, Duration::Fixed(1d) })", "{}")
                + "; expand mk(rows);";
        assertTrue(codes(src).contains("R003"));
    }

    @Test
    void commandScopedAnnotationOnLayoutReportsR005() {
        final String src = "schema Row { Text key; } matrix<Row> rows { row(\"k\"); }"
                + " transform<Row -> Layout> mk = (r) -> "
                + LangFixture.layout("r.key", "Measure::MUTE", "Duration::Fixed(1h)",
                "Escalation::None", "{ Annotation::Reason(\"x\") }") + "; expand mk(rows);";
        assertTrue(codes(src).contains("R005"));
    }

    @Test
    void unarmedRuleReportsW003() {
        final String src = "rule<Chat> r { condition { trigger = Trigger::Atomic; guard = Guard::Always; }"
                + " => verdict = (e) -> " + LangFixture.sanction("Measure::WARN", "Duration::Permanent") + "; }";
        final Planner.Result res = LangFixture.plan(src);
        assertTrue(res.ok());
        assertTrue(LangFixture.codes(res.diagnostics()).contains("W003"));
    }

    @Test
    void validUnitProducesNoDiagnostics() {
        final Planner.Result res = LangFixture.plan(LangFixture.chatRule("Guard::Always",
                "(e) -> " + LangFixture.sanction("Measure::WARN", "Duration::Permanent")));
        assertTrue(res.ok(), () -> LangFixture.render(res.diagnostics()));
        assertFalse(res.diagnostics().iterator().hasNext());
    }
}