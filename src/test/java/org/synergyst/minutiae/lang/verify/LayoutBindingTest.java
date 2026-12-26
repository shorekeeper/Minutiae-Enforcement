package org.synergyst.minutiae.lang.verify;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.annotation.AnnotationCatalog;
import org.synergyst.minutiae.annotation.AnnotationTokenParser;
import org.synergyst.minutiae.annotation.RawAnnotation;
import org.synergyst.minutiae.lang.LangFixture;
import org.synergyst.minutiae.lang.plan.Planner;
import org.synergyst.minutiae.layout.Layout;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.time.DurationSpec;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class LayoutBindingTest {

    private static final long DAY = 86_400_000L;
    private static final String COUNT = "minutiae.annotation.count";

    private static final Layout TOXIC = layout("toxic", Measure.MUTE, d("3h"), new DurationSpec[]{d("3h"), d("1d")});
    private static final Layout WARNED = layout("warned", Measure.MUTE, d("3h"), new DurationSpec[0], "@warn-first(2)");
    private static final Layout CHEAT = layout("cheat", Measure.CUSTODY, null, new DurationSpec[0]);

    private static DurationSpec d(final String raw) {
        return DurationSpec.parse(raw);
    }

    private static Layout layout(final String key, final Measure measure, final DurationSpec duration,
                                 final DurationSpec[] ladder, final String... annotations) {
        final RawAnnotation[] parsed = new RawAnnotation[annotations.length];
        for (int i = 0; i < annotations.length; i++) {
            parsed[i] = AnnotationTokenParser.parse(annotations[i]);
        }
        return new Layout(key, false, "P.2.4", null, measure, duration, ladder, parsed);
    }

    private static VerifyContext context(final Predicate<String> grants, final ToLongFunction<String> limitation,
                                         final Layout... layouts) {
        final Map<String, Layout> byKey = new HashMap<>();
        for (final Layout layout : layouts) {
            byKey.put(layout.key(), layout);
        }
        return new VerifyContext(AnnotationCatalog.builtIn(), null, grants, limitation, byKey::get);
    }

    private static String under(final String layout, final String measure, final String duration,
                                final String annotations) {
        return LangFixture.chatRule("Guard::Always", "(e) -> " + LangFixture.descriptor(
                "\"" + layout + "\"", measure, duration, "Escalation::None", annotations));
    }

    private static List<String> codes(final String src, final VerifyContext context) {
        return LangFixture.codes(LangFixture.plan(src, context).diagnostics());
    }

    @Test
    void unknownLayoutReportsR012() {
        final Planner.Result res = LangFixture.plan(
                under("nope", "Measure::MUTE", "Duration::Permanent", "{}"), context(null, null, TOXIC));
        assertFalse(res.ok());
        assertTrue(LangFixture.codes(res.diagnostics()).contains("R012"));
    }

    @Test
    void bindingIsDeferredUntilTheLayoutsAreKnown() {
        final String src = under("toxic", "Measure::MUTE", "Duration::Permanent", "{}");
        final Planner.Result planned = LangFixture.plan(src);
        assertTrue(planned.ok(), () -> LangFixture.render(planned.diagnostics()));
        assertEquals(1, planned.uses().size());

        assertSame(planned, Planner.bind(planned, src, context(null, null, TOXIC)));
        final Planner.Result unbound = Planner.bind(planned, src, context(null, null));
        assertFalse(unbound.ok());
        assertTrue(LangFixture.codes(unbound.diagnostics()).contains("R012"));
    }

    @Test
    void annotationsOfTheLayoutNeedTheirGrants() {
        final String src = under("warned", "Measure::MUTE", "Duration::Permanent", "{}");
        assertTrue(codes(src, context(Set.of(COUNT)::contains, null, WARNED)).contains("R009"));
        assertFalse(codes(src, context(Set.of(COUNT, "minutiae.annotation.warn-first")::contains, null, WARNED))
                .contains("R009"));
    }

    @Test
    void commutationNeedsTheGrantOfItsDirection() {
        final String harsher = under("toxic", "Measure::SUSPENSION", "Duration::Permanent", "{}");
        assertTrue(codes(harsher, context(Set.of(COUNT)::contains, null, TOXIC)).contains("R009"));
        assertFalse(codes(harsher, context(Set.of(COUNT, "minutiae.commute.aggravate")::contains, null, TOXIC))
                .contains("R009"));

        final String lighter = under("toxic", "Measure::WARN", "Duration::Permanent", "{}");
        assertTrue(codes(lighter, context(Set.of(COUNT)::contains, null, TOXIC)).contains("R009"));
        assertFalse(codes(lighter, context(Set.of(COUNT, "minutiae.commute.mitigate")::contains, null, TOXIC))
                .contains("R009"));

        // The layout's own measure is no commutation.
        assertFalse(codes(under("toxic", "Measure::MUTE", "Duration::Permanent", "{}"),
                context(Set.of(COUNT)::contains, null, TOXIC)).contains("R009"));
    }

    @Test
    void fixedDurationOutsideTheGuidelineNeedsAGround() {
        final VerifyContext context = context(null, null, TOXIC);
        assertFalse(codes(under("toxic", "Measure::MUTE", "Duration::Fixed(1d)", "{}"), context).contains("R013"));
        assertTrue(codes(under("toxic", "Measure::MUTE", "Duration::Fixed(2h)", "{}"), context).contains("R013"));
        assertFalse(codes(under("toxic", "Measure::MUTE", "Duration::Fixed(2h)",
                "{ Annotation::Depart(\"agreed with the duty officer\") }"), context).contains("R013"));
        assertTrue(codes(under("toxic", "Measure::MUTE", "Duration::Fixed(2h)",
                "{ Annotation::Depart(\" \") }"), context).contains("R013"));
    }

    @Test
    void temporalMeasureNeedsASpanFromTheLayoutOrTheDescriptor() {
        final VerifyContext context = context(null, null, CHEAT);
        assertTrue(codes(under("cheat", "Measure::MUTE", "Duration::Permanent", "{}"), context).contains("R006"));
        // A layout without a duration and without a ladder sets no guideline, so any fixed span is admitted.
        final Planner.Result fixed = LangFixture.plan(under("cheat", "Measure::MUTE", "Duration::Fixed(1h)", "{}"), context);
        assertTrue(fixed.ok(), () -> LangFixture.render(fixed.diagnostics()));
    }

    @Test
    void triggerWindowIsHeldToTheLimitationOfTheLayoutRule() {
        final String src = "rule<Chat> r { condition {"
                + " trigger = Trigger::Repeated { .count = 3, .within = 2d, .group_by = GroupBy::Subject };"
                + " guard = Guard::Always; } => verdict = (e) -> "
                + LangFixture.descriptor("\"toxic\"", "Measure::MUTE", "Duration::Permanent", "Escalation::None", "{}")
                + "; } automaton a { use r; }";
        assertTrue(codes(src, context(null, id -> id.equals("P.2.4") ? DAY : 0L, TOXIC)).contains("R011"));
        assertFalse(codes(src, context(null, id -> 0L, TOXIC)).contains("R011"));
    }
}