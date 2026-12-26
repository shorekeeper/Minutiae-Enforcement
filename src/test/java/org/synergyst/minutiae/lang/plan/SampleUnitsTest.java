package org.synergyst.minutiae.lang.plan;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.annotation.AnnotationCatalog;
import org.synergyst.minutiae.engine.EventKind;
import org.synergyst.minutiae.lang.LangFixture;
import org.synergyst.minutiae.lang.verify.VerifyContext;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Plans the sample units against the shipped rule identifiers and the default system-actor grants, so a sample cannot drift from the language or from the default configuration.
 */
final class SampleUnitsTest {

    private static final Set<String> RULES = Set.of(
            "P.1.1", "P.1.2", "P.2.1", "P.2.4", "P.3.1", "P.3.2", "P.4.1", "P.5.1", "P.5.2");

    private static final Set<String> GRANTS = Set.of(
            "minutiae.command.enforce", "minutiae.annotation.as", "minutiae.annotation.measure",
            "minutiae.annotation.count", "minutiae.annotation.evidence", "minutiae.annotation.escalate",
            "minutiae.annotation.notify", "minutiae.annotation.silent", "minutiae.annotation.shadow",
            "minutiae.commute.mitigate");

    private static UnitPlan planned(final String name) throws IOException {
        final String source;
        try (final InputStream in = SampleUnitsTest.class.getResourceAsStream("/alam/" + name)) {
            assertNotNull(in, name + " is not on the classpath");
            source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        final Planner.Result res = Planner.plan(name, source, RULES::contains, path -> null,
                new VerifyContext(AnnotationCatalog.builtIn(), null, GRANTS::contains));
        assertTrue(res.ok() && res.diagnostics().isEmpty(), () -> LangFixture.render(res.diagnostics()));
        return res.plan();
    }

    @Test
    void commandUnitPlans() throws IOException {
        assertEquals(EventKind.COMMAND, planned("command_watch.alam").automata().get("command_watch").get(0).primaryKind());
    }

    @Test
    void cooledUnitPlans() throws IOException {
        final TriggerPlan trigger = planned("cooled_watch.alam").automata().get("cooled_watch").get(0).trigger();
        assertEquals(30_000L, assertInstanceOf(TriggerPlan.Cooled.class, trigger).everyMs());
    }

    @Test
    void priorityUnitPlans() throws IOException {
        final UnitPlan plan = planned("priority_watch.alam");
        assertEquals(10, plan.priorities().get("claim_high").intValue());
        assertEquals(0, plan.priorities().get("claim_low").intValue());
        assertTrue(plan.automata().get("claim_high").get(0).exclusive());
        assertFalse(plan.automata().get("claim_low").get(0).exclusive());
    }

    @Test
    void evasionUnitPlans() throws IOException {
        final UnitPlan plan = planned("evasion_watch.alam");
        assertEquals(2, plan.ruleCount());
        assertEquals(EventKind.EVASION, plan.automata().get("evasion_watch").get(0).primaryKind());
    }

    @Test
    void layoutUnitPlans() throws IOException {
        assertEquals(1, planned("layout_probe.alam").ruleCount());
    }
}