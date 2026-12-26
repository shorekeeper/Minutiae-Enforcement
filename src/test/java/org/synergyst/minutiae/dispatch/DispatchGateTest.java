package org.synergyst.minutiae.dispatch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
import org.synergyst.minutiae.message.MessageService;
import org.synergyst.minutiae.storage.Storage;
import org.synergyst.minutiae.web.WebCommandSender;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the order of the gates behind a held condition: verdict, standard of proof, throttle. Every case stops before a sanction is resolved, so the engine runs without a resolver and an executor.
 */
final class DispatchGateTest {

    private static final KernelLogger LOG =
            new KernelLogger(LoggerFactory.getLogger("test"), System.nanoTime(), false);
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-000000000003");

    @TempDir
    Path dir;

    private final AtomicInteger firings = new AtomicInteger();

    /** A storage whose every stage completes at once; recorded firings are counted. */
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

    private MessageService messages() {
        final MessageService service = new MessageService(LOG, dir.toFile(), name -> {
        }, name -> DispatchGateTest.class.getClassLoader().getResourceAsStream(name), "en", false, 32);
        service.boot();
        return service;
    }

    private DispatchEngine engine(final String source, final int perMinute) {
        final Planner.Result planned = LangFixture.plan(source);
        assertTrue(planned.ok(), () -> LangFixture.render(planned.diagnostics()));
        final UnitPlan unit = planned.plan();
        final List<ArmedRule> rules = new ArrayList<>();
        for (final Map.Entry<String, List<RulePlan>> e : unit.automata().entrySet()) {
            for (final RulePlan plan : e.getValue()) {
                rules.add(new ArmedRule(e.getKey(), unit.priorities().getOrDefault(e.getKey(), 0), plan, unit.interp()));
            }
        }
        // A zero cooldown holds an opened breaker until a rearm, so a trip stays observable under the fixed test clock.
        final SafetyConfig safety = new SafetyConfig(false, Set.of(), perMinute, 0L,
                new SystemActor("SYSTEM", Set.of(), true), new ArmingOverlay());
        final ProofStandards standards = ProofStandards.from(null, LOG);
        return new DispatchEngine(LOG, () -> rules, null, null, messages(), null, storage(),
                () -> safety, () -> standards, new LangFixture.FakeEnv(), () -> null, target -> false);
    }

    private static String rule(final String header, final String sanction) {
        return header + " { condition { trigger = Trigger::Atomic; guard = Guard::Always; } => verdict = (e) -> "
                + sanction + "; }\n";
    }

    private static EventFacts evasion(final double score) {
        return new EventFacts(EventKind.EVASION, BOB, "Bob", Map.of("score", score, "banned", ""));
    }

    private static final String HOLD =
            rule("rule<Evasion> hold", LangFixture.sanction("Measure::SUSPENSION", "Duration::Fixed(7d)"));

    private static final String CLAIMED =
            rule("rule<Evasion> strict exclusive", LangFixture.sanction("Measure::SUSPENSION", "Duration::Fixed(7d)"))
                    + rule("rule<Evasion> mild", LangFixture.sanction("Measure::WARN", "Duration::Permanent"))
                    + "automaton hi { priority 5; use strict; } automaton lo { use mild; }";

    @Test
    void rejectionByTheStandardTakesNoUnitOfTheThrottle() {
        final DispatchEngine engine = engine(HOLD + "automaton a { use hold; }", 1);
        // With a limit of one, a second consumed unit would open the breaker.
        engine.handle(evasion(0.5d));
        engine.handle(evasion(0.5d));
        engine.handle(evasion(0.5d));
        assertFalse(engine.isTripped("a"));
        assertEquals(3, firings.get());
    }

    @Test
    void faultingVerdictStaysBoundedByTheBreaker() {
        final String source = rule("rule<Chat> broken", LangFixture.sanction("Measure::WARN", "Duration::Permanent",
                "Annotation::Reason(substring(e.message, 0, 5))")) + "automaton a { use broken; }";
        final DispatchEngine engine = engine(source, 1);
        final EventFacts chat = new EventFacts(EventKind.CHAT, BOB, "Bob", Map.of("message", "hi", "length", 2L));
        engine.handle(chat);
        assertFalse(engine.isTripped("a"));
        engine.handle(chat);
        assertTrue(engine.isTripped("a"));
        assertEquals(1, firings.get());
    }

    @Test
    void exclusiveRuleBelowTheStandardStillClaimsTheEvent() {
        final DispatchEngine engine = engine(CLAIMED, 30);
        // The score meets the standard of the lighter rule; it is not gated, because the exclusive rule ahead of it claimed the event.
        engine.handle(evasion(0.5d));
        assertEquals(1, firings.get());
    }

    @Test
    void simulationReportsSuppressedCandidates() {
        final DispatchEngine engine = engine(CLAIMED, 30);
        final WebCommandSender to = new WebCommandSender(null, "tester", node -> true);
        engine.simulate(evasion(0.5d), to);
        final List<String> replies = to.replies();
        assertTrue(replies.stream().anyMatch(r -> r.contains("strict") && r.contains("BELOW_STANDARD")), replies::toString);
        assertTrue(replies.stream().anyMatch(r -> r.contains("mild") && r.contains("SUPPRESSED")), replies::toString);
        assertEquals(0, firings.get());
    }
}