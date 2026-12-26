package org.synergyst.minutiae.lang.verify;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.annotation.AnnotationCatalog;
import org.synergyst.minutiae.lang.LangFixture;

import java.util.List;
import java.util.function.ToLongFunction;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class LimitationTest {

    private static final long DAY = 86_400_000L;

    private static String repeated(final String within, final String descriptor) {
        return "rule<Chat> r { condition {"
                + " trigger = Trigger::Repeated { .count = 3, .within = " + within + ", .group_by = GroupBy::Subject };"
                + " guard = Guard::Always; } => verdict = (e) -> " + descriptor + "; } automaton a { use r; }";
    }

    private static List<String> codes(final String src, final ToLongFunction<String> limitation) {
        return LangFixture.codes(LangFixture.plan(src,
                new VerifyContext(AnnotationCatalog.builtIn(), null, null, limitation)).diagnostics());
    }

    private static String bare() {
        return LangFixture.sanction("Measure::WARN", "Duration::Permanent");
    }

    @Test
    void windowBeyondTheLimitationReportsR011() {
        assertTrue(codes(repeated("2d", bare()), id -> DAY).contains("R011"));
    }

    @Test
    void windowWithinTheLimitationPasses() {
        assertFalse(codes(repeated("12h", bare()), id -> DAY).contains("R011"));
    }

    @Test
    void ruleWithoutLimitationIsUnbounded() {
        assertFalse(codes(repeated("2d", bare()), id -> 0L).contains("R011"));
    }

    @Test
    void layoutDefersThePrimaryRule() {
        final String withLayout = LangFixture.descriptor("\"toxic\"", "Measure::WARN", "Duration::Permanent",
                "Escalation::None", "{}");
        assertFalse(codes(repeated("2d", withLayout), id -> DAY).contains("R011"));
    }
}