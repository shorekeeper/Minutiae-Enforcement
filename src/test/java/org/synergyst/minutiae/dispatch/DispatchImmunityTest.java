package org.synergyst.minutiae.dispatch;

import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.engine.ArmingOverlay;
import org.synergyst.minutiae.engine.EventFacts;
import org.synergyst.minutiae.engine.EventKind;
import org.synergyst.minutiae.engine.ProofStandards;
import org.synergyst.minutiae.engine.SafetyConfig;
import org.synergyst.minutiae.engine.SystemActor;
import org.synergyst.minutiae.lang.LangFixture;
import org.synergyst.minutiae.lang.plan.Planner;
import org.synergyst.minutiae.lang.plan.RulePlan;
import org.synergyst.minutiae.lang.plan.UnitPlan;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.Storage;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the gate that spares an immune target. The engine runs without a resolver, so a firing that passes the gates faults inside the firing path and is recorded as rejected; the count of recorded firings therefore tells how many firings passed.
 */
final class DispatchImmunityTest {

    private static final KernelLogger LOG =
            new KernelLogger(LoggerFactory.getLogger("test"), System.nanoTime(), false);
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-000000000004");
    private static final EventFacts CHAT =
            new EventFacts(EventKind.CHAT, BOB, "Bob", Map.of("message", "hi", "length", 2L));

    private final AtomicInteger firings = new AtomicInteger();
    private final LangFixture.FakeEnv env = new LangFixture.FakeEnv();

    private Storage storage() {
        return (Storage) Proxy.newProxyInstance(Storage.class.getClassLoader(), new Class<?>[]{Storage.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("recordFiring")) {
                        firings.incrementAndGet();
                    }
                    return CompletableFuture.class.isAssignableFrom(method.getReturnType())
                            ? CompletableFuture.completedFuture(null) : null;
                });
    }

    /** Builds an engine over one atomic chat rule of automaton {@code a}, limited to one firing per minute. */
    private DispatchEngine engine(final boolean armed, final Predicate<UUID> immune, final String dryRun) {
        final String sanction = LangFixture.sanction("Measure::WARN", "Duration::Permanent")
                .replace("DryRun::InheritSafety", dryRun);
        final Planner.Result planned = LangFixture.plan(LangFixture.chatRule("Guard::Always", "(e) -> " + sanction));
        assertTrue(planned.ok(), () -> LangFixture.render(planned.diagnostics()));
        final UnitPlan unit = planned.plan();
        final List<ArmedRule> rules = new ArrayList<>();
        for (final Map.Entry<String, List<RulePlan>> e : unit.automata().entrySet()) {
            for (final RulePlan plan : e.getValue()) {
                rules.add(new ArmedRule(e.getKey(), 0, plan, unit.interp()));
            }
        }
        // A zero cooldown holds an opened breaker until a rearm, so a trip stays observable.
        final SafetyConfig safety = new SafetyConfig(armed, Set.of(), 1, 0L,
                new SystemActor("SYSTEM", Set.of(), true), new ArmingOverlay());
        final ProofStandards standards = ProofStandards.from(null, LOG);
        return new DispatchEngine(LOG, () -> rules, null, null, null, null, storage(),
                () -> safety, () -> standards, env, () -> null, immune);
    }

    @Test
    void immuneTargetTakesNoUnitOfTheThrottleAndIsReportedOncePerSpan() {
        final DispatchEngine engine = engine(true, BOB::equals, "DryRun::InheritSafety");
        engine.handle(CHAT);
        engine.handle(CHAT);
        engine.handle(CHAT);
        // With a limit of one, a second consumed unit would have opened the breaker.
        assertFalse(engine.isTripped("a"));
        assertEquals(1, firings.get());

        env.clock += 60_000L;
        engine.handle(CHAT);
        assertEquals(2, firings.get());
        assertFalse(engine.isTripped("a"));
    }

    @Test
    void ordinaryTargetConsumesTheThrottle() {
        final DispatchEngine engine = engine(true, target -> false, "DryRun::InheritSafety");
        engine.handle(CHAT);
        assertFalse(engine.isTripped("a"));
        engine.handle(CHAT);
        assertTrue(engine.isTripped("a"));
        assertEquals(1, firings.get());
    }

    @Test
    void automatonThatAppliesNothingIsGatedAsUsual() {
        final DispatchEngine unarmed = engine(false, BOB::equals, "DryRun::InheritSafety");
        unarmed.handle(CHAT);
        unarmed.handle(CHAT);
        assertTrue(unarmed.isTripped("a"));

        final DispatchEngine forced = engine(true, BOB::equals, "DryRun::Forced");
        forced.handle(CHAT);
        forced.handle(CHAT);
        assertTrue(forced.isTripped("a"));
    }
}