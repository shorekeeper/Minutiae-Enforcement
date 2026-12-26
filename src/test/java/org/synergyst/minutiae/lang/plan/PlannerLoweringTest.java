package org.synergyst.minutiae.lang.plan;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.engine.EventKind;
import org.synergyst.minutiae.lang.LangFixture;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class PlannerLoweringTest {

    private static final String LIB = "const Duration BASE = 3h;\n"
            + "template<Measure M> verdict v = (e) -> "
            + LangFixture.sanction("M", "Duration::Fixed(BASE)") + ";\n"
            + "rule<Chat> lr { condition { trigger = Trigger::Atomic; guard = Guard::Always; }"
            + " => verdict = v<Measure::MUTE>; }\n"
            + "automaton lib_auto { use lr; }\n";

    private static final String MAIN = "import \"lib/common.alam\";\n"
            + "rule<Chat> r { condition { trigger = Trigger::Atomic; guard = Guard::Always; }"
            + " => verdict = v<Measure::MUTE>; }\n"
            + "automaton a { use r; }\n";

    @Test
    void importSplicesLibraryDeclarations() {
        final Planner.Result res = LangFixture.plan(MAIN, Map.of("lib/common.alam", LIB));
        assertTrue(res.ok(), () -> LangFixture.render(res.diagnostics()));
        assertEquals(1, res.plan().ruleCount());
        assertEquals(List.of("a"), List.copyOf(res.plan().automata().keySet()));
        assertTrue(LangFixture.codes(res.diagnostics()).contains("W005"));
    }

    @Test
    void importedSourceIsSplicedOnce() {
        final String main = "import \"lib/a.alam\"; import \"lib/b.alam\";" + MAIN.substring(MAIN.indexOf('\n') + 1);
        final Planner.Result res = LangFixture.plan(main, Map.of(
                "lib/a.alam", "import \"lib/common.alam\";",
                "lib/b.alam", "import \"lib/common.alam\";",
                "lib/common.alam", LIB));
        assertTrue(res.ok(), () -> LangFixture.render(res.diagnostics()));
    }

    @Test
    void missingImportReportsI001() {
        final Planner.Result res = LangFixture.plan(MAIN, Map.of());
        assertTrue(LangFixture.codes(res.diagnostics()).contains("I001"));
        assertFalse(res.ok());
    }

    @Test
    void importCycleReportsI002() {
        final Planner.Result res = LangFixture.plan("import \"lib/a.alam\";", Map.of(
                "lib/a.alam", "import \"lib/b.alam\";",
                "lib/b.alam", "import \"lib/a.alam\";"));
        assertTrue(LangFixture.codes(res.diagnostics()).contains("I002"));
    }

    @Test
    void escapingPathReportsI003() {
        final Planner.Result res = LangFixture.plan("import \"../x.alam\";", Map.of());
        assertEquals(List.of("I003"), LangFixture.codes(res.diagnostics()));
    }

    @Test
    void importedDiagnosticsArePrefixedWithPath() {
        final Planner.Result res = LangFixture.plan("import \"lib/bad.alam\";",
                Map.of("lib/bad.alam", "const Int x = ;"));
        assertTrue(res.diagnostics().get(0).message().startsWith("lib/bad.alam: "));
    }

    @Test
    void repeatedTriggerLowersToPlanData() {
        final Planner.Result res = LangFixture.plan(
                "rule<Chat> r { condition {"
                        + " trigger = Trigger::Repeated { .count = 4, .within = 20s, .group_by = GroupBy::Global };"
                        + " guard = Guard::Always; } => verdict = (e) -> "
                        + LangFixture.sanction("Measure::WARN", "Duration::Permanent") + "; }"
                        + " automaton a { use r; }");
        assertTrue(res.ok(), () -> LangFixture.render(res.diagnostics()));
        final RulePlan plan = res.plan().automata().get("a").get(0);
        final TriggerPlan.Repeated rep = assertInstanceOf(TriggerPlan.Repeated.class, plan.trigger());
        assertEquals(4, rep.count());
        assertEquals(20_000L, rep.withinMs());
        assertEquals(TriggerPlan.Part.Kind.GLOBAL, rep.part().kind());
        assertEquals(EventKind.CHAT, plan.primaryKind());
    }

    @Test
    void sequenceStepCountMismatchReportsV002() {
        final Planner.Result res = LangFixture.plan(
                "rule<Chat, Break> r { condition {"
                        + " trigger = Trigger::Sequence { .within = 1m, .group_by = GroupBy::Subject,"
                        + " .steps = { Step<Chat> { .guard = Guard::Always } } };"
                        + " guard = (c, b) -> true; } => verdict = (c, b) -> "
                        + LangFixture.sanction("Measure::WARN", "Duration::Permanent").replace("e.subject", "c.subject")
                        + "; } automaton a { use r; }");
        assertTrue(LangFixture.codes(res.diagnostics()).contains("V002"));
    }

    @Test
    void expansionStampsLayouts() {
        final Planner.Result res = LangFixture.plan(
                "schema Row { Text key; }\n matrix<Row> rows { row(\"k1\"); row(\"k2\"); }\n"
                        + "transform<Row -> Layout> mk = (r) -> "
                        + LangFixture.layout("r.key", "Measure::MUTE", "Duration::Fixed(1h)",
                        "Escalation::None", "{}") + ";\n expand mk(rows);");
        assertTrue(res.ok(), () -> LangFixture.render(res.diagnostics()));
        assertEquals(2, res.plan().layouts().size());
        assertEquals("k2", res.plan().layouts().get(1).key());
    }
}