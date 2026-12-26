package org.synergyst.minutiae.lang.verify;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.annotation.AnnotationCatalog;
import org.synergyst.minutiae.annotation.AnnotationMatrix;
import org.synergyst.minutiae.lang.LangFixture;
import org.synergyst.minutiae.lang.plan.Planner;
import org.synergyst.minutiae.log.KernelLogger;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class SanctionVerifierTest {

    private static String rule(final String descriptor) {
        return LangFixture.chatRule("Guard::Always", "(e) -> " + descriptor);
    }

    private static String bare(final String measure, final String duration, final String annotations) {
        return LangFixture.descriptor("\"\"", measure, duration, "Escalation::None", annotations);
    }

    private static List<String> codes(final String descriptor) {
        return LangFixture.codes(LangFixture.plan(rule(descriptor)).diagnostics());
    }

    private static List<String> codes(final String descriptor, final VerifyContext context) {
        return LangFixture.codes(LangFixture.plan(rule(descriptor), context).diagnostics());
    }

    /** A context whose matrix declares one conflict (silent, notify) and one requirement (ghost requires evidence). */
    private static VerifyContext related() {
        final YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("conflicts", List.of(List.of("silent", "notify")));
        cfg.set("requires.ghost", List.of("evidence"));
        final AnnotationCatalog catalog = AnnotationCatalog.builtIn();
        final KernelLogger log = new KernelLogger(LoggerFactory.getLogger("test"), System.nanoTime(), false);
        return new VerifyContext(catalog, AnnotationMatrix.build(catalog, cfg, log), null);
    }

    private static VerifyContext granted(final String... nodes) {
        final Predicate<String> grants = Set.of(nodes)::contains;
        return new VerifyContext(AnnotationCatalog.builtIn(), null, grants);
    }

    @Test
    void temporalMeasureWithoutFixedDurationReportsR006() {
        assertTrue(codes(bare("Measure::MUTE", "Duration::Permanent", "{}")).contains("R006"));
    }

    @Test
    void instantaneousMeasureWithFixedDurationReportsR006() {
        assertTrue(codes(bare("Measure::KICK", "Duration::Fixed(1h)", "{}")).contains("R006"));
    }

    @Test
    void layoutSuppliesTheDuration() {
        final Planner.Result res = LangFixture.plan(rule(LangFixture.descriptor(
                "\"toxic\"", "Measure::MUTE", "Duration::Permanent", "Escalation::None", "{}")));
        assertTrue(res.ok(), () -> LangFixture.render(res.diagnostics()));
    }

    @Test
    void everyBranchOfOneVaryingFieldIsChecked() {
        assertTrue(codes(bare("Measure::MUTE",
                "select { e.length > 10 => Duration::Fixed(1h), otherwise => Duration::Permanent }", "{}"))
                .contains("R006"));
    }

    @Test
    void twoVaryingFieldsDegradeToW007() {
        final Planner.Result res = LangFixture.plan(rule(bare(
                "select { e.length > 10 => Measure::MUTE, otherwise => Measure::WARN }",
                "select { e.length > 10 => Duration::Fixed(1h), otherwise => Duration::Permanent }", "{}")));
        assertTrue(res.ok(), () -> LangFixture.render(res.diagnostics()));
        assertTrue(LangFixture.codes(res.diagnostics()).contains("W007"));
    }

    @Test
    void computedAnnotationListReportsW007() {
        final Planner.Result res = LangFixture.plan(rule(bare("Measure::WARN", "Duration::Permanent",
                "filter({ Annotation::Silent }, (a) -> true)")));
        assertTrue(res.ok(), () -> LangFixture.render(res.diagnostics()));
        assertTrue(LangFixture.codes(res.diagnostics()).contains("W007"));
    }

    @Test
    void invalidAnnotationParameterReportsR007() {
        assertTrue(codes(bare("Measure::WARN", "Duration::Permanent", "{ Annotation::WarnFirst(0) }"))
                .contains("R007"));
    }

    @Test
    void conflictingAnnotationsReportR008() {
        assertTrue(codes(bare("Measure::WARN", "Duration::Permanent",
                "{ Annotation::Silent, Annotation::Notify(\"staff\") }"), related()).contains("R008"));
    }

    @Test
    void unmetRequirementIsCheckedOnlyWithoutLayout() {
        assertTrue(codes(bare("Measure::WARN", "Duration::Permanent", "{ Annotation::Ghost }"), related())
                .contains("R008"));
        assertFalse(codes(LangFixture.descriptor("\"toxic\"", "Measure::WARN", "Duration::Permanent",
                "Escalation::None", "{ Annotation::Ghost }"), related()).contains("R008"));
    }

    @Test
    void missingGrantReportsR009() {
        final String descriptor = bare("Measure::WARN", "Duration::Permanent", "{ Annotation::Notify(\"staff\") }");
        assertTrue(codes(descriptor, granted("minutiae.annotation.measure", "minutiae.annotation.count"))
                .contains("R009"));
        assertTrue(codes(descriptor, granted("minutiae.annotation.notify", "minutiae.annotation.count"))
                .contains("R009"));
        assertFalse(codes(descriptor, granted("minutiae.annotation.measure", "minutiae.annotation.count",
                "minutiae.annotation.notify")).contains("R009"));
    }

    @Test
    void ladderWithoutLayoutReportsW006() {
        final Planner.Result res = LangFixture.plan(rule(LangFixture.descriptor("\"\"", "Measure::MUTE",
                "Duration::Fixed(1h)", "Escalation::Steps({ Duration::Fixed(1d) })", "{}")));
        assertTrue(res.ok(), () -> LangFixture.render(res.diagnostics()));
        assertTrue(LangFixture.codes(res.diagnostics()).contains("W006"));
    }

    @Test
    void templateInstantiationIsCheckedPerArgumentVector() {
        final String template = "template<Measure M, Duration D> verdict v = (e) -> "
                + bare("M", "Duration::Fixed(D)", "{}") + ";\n";
        final Planner.Result good = LangFixture.plan(template
                + LangFixture.chatRule("Guard::Always", "(e) -> v<Measure::MUTE, 1h>(e)"));
        assertTrue(good.ok(), () -> LangFixture.render(good.diagnostics()));
        final Planner.Result bad = LangFixture.plan(template
                + LangFixture.chatRule("Guard::Always", "(e) -> v<Measure::WARN, 1h>(e)"));
        assertTrue(LangFixture.codes(bad.diagnostics()).contains("R006"));
    }
}