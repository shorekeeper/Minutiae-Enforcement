package org.synergyst.minutiae.dispatch;

import org.bukkit.command.CommandSender;
import org.synergyst.minutiae.annotation.RawAnnotation;
import org.synergyst.minutiae.command.parse.ParsedCommand;
import org.synergyst.minutiae.engine.EventFacts;
import org.synergyst.minutiae.engine.EventKind;
import org.synergyst.minutiae.engine.FireDecision;
import org.synergyst.minutiae.engine.GuardEnvironment;
import org.synergyst.minutiae.engine.ProofStandards;
import org.synergyst.minutiae.engine.SafetyConfig;
import org.synergyst.minutiae.engine.SequenceTracker;
import org.synergyst.minutiae.engine.Throttle;
import org.synergyst.minutiae.engine.WindowTracker;
import org.synergyst.minutiae.execute.SanctionExecutor;
import org.synergyst.minutiae.lang.eval.Value;
import org.synergyst.minutiae.lang.plan.RulePlan;
import org.synergyst.minutiae.lang.plan.TriggerPlan;
import org.synergyst.minutiae.lang.run.EventAdapter;
import org.synergyst.minutiae.lang.run.Interp;
import org.synergyst.minutiae.lang.run.SanctionMaterializer;
import org.synergyst.minutiae.lifecycle.Reloadable;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.message.Arg;
import org.synergyst.minutiae.message.MessageKey;
import org.synergyst.minutiae.message.MessageService;
import org.synergyst.minutiae.notify.NotificationService;
import org.synergyst.minutiae.resolve.ResolveException;
import org.synergyst.minutiae.resolve.ResolvedSanction;
import org.synergyst.minutiae.resolve.SanctionResolver;
import org.synergyst.minutiae.storage.FiringRow;
import org.synergyst.minutiae.storage.Storage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Dispatch engine binding armed rule plans to platform events.
 *
 * <p>At construction the engine indexes every armed rule under each event kind its trigger observes: an atomic or repeated rule under its single event, a sequence rule under the kind of every step. On each incoming event the engine gates every candidate and fires those that pass.
 *
 * <h2>Gating</h2>
 * <p>An automaton whose breaker is open is rejected outright. An atomic trigger requires only a passing guard. A repeated trigger requires a passing guard on each occurrence and fires when the recurrence window reaches its threshold within its span, accrued per partition. A sequence trigger advances a per-partition partial match whose step admission is decided by the plan's step-guard closures; only completion fires. Once the trigger and the guard hold, the verdict is applied, and on an evasion event the posterior carried by the event is held to the standard of proof of the measure the verdict asks for; the check runs on the verdict because only the verdict names the measure. A firing that survives both consumes one unit of the owning automaton's per-minute throttle; saturating the throttle opens the automaton's breaker for the configured cooldown, bounding the blast radius of a misbehaving definition without requiring a restart to recover. A firing rejected by the standard consumes nothing. A verdict that faults consumes a unit, so a definition whose verdict faults on every event stays bounded by the breaker.
 *
 * <h2>Immunity</h2>
 * <p>An armed automaton applies no effect to an immune target. Such a firing is evaluated in dry-run and reported to staff; it takes no unit of the throttle, so staff cannot open the breaker of an automaton that watches them. The reports are bounded instead: one per rule and target per minute, a firing inside that span being dropped unrecorded. An automaton that is not armed, and a descriptor that forces dry-run, apply nothing to anyone and are gated as usual.
 *
 * <h2>Sequence fact capture</h2>
 * <p>A sequence rule's guard and verdict observe every participating event, not only the completing one. The engine captures the facts of each admitted step per partition, synchronising the capture list with the transition the tracker reports: an advance appends, a restart replaces, a completion drains the list and supplies the full argument vector. Capture entries are reclaimed by an amortised sweep that drops partitions whose tracker holds no partial match.
 *
 * <h2>Firing</h2>
 * <p>The rule guard is applied to the full argument vector; a guard fault is absorbed as an unsatisfied guard. The sanction descriptor the verdict yielded during gating is materialised onto the command surface and driven through the shared resolver and executor under the system actor's permission predicate. An automaton that is not armed, and any descriptor carrying the forced dry-run term, is evaluated in dry-run. Every non-simulated firing appends an audit entry, as does a rejection by the standard and a verdict fault.
 *
 * <h2>Threading</h2>
 * <p>{@link #handle} is invoked from platform event threads: the main thread for most kinds, the asynchronous chat thread for chat. Every tracking structure is concurrent and every per-partition mutation is confined under a partition monitor, so a sequence rule indexed under two event kinds is advanced safely from both. Guard and verdict evaluation read only cached environment values and perform no I/O on the calling thread. Firing delegates persistence and reporting to the executor, which marshals player-facing work to the main thread itself.
 */
public final class DispatchEngine implements Reloadable {

    private static final int CAPTURE_SWEEP_EVERY = 512;

    /** Shortest distance between two reported firings of one rule on one immune target, in milliseconds. */
    private static final long IMMUNE_REPORT_MS = 60_000L;

    private final KernelLogger log;
    private final SanctionResolver resolver;
    private final SanctionExecutor executor;
    private final MessageService messages;
    private final NotificationService notifications;
    private final Storage storage;
    private final Supplier<SafetyConfig> safety;
    private final Supplier<ProofStandards> standards;
    private final GuardEnvironment env;
    private final Supplier<CommandSender> sink;
    private final Predicate<UUID> immune;
    private final WindowTracker immuneReports = new WindowTracker();

    private final Throttle throttle;
    private final WindowTracker windows = new WindowTracker();
    private final SequenceTracker sequences = new SequenceTracker();
    private final Map<String, List<EventFacts>> captures = new ConcurrentHashMap<>(64);
    private final AtomicInteger captureOps = new AtomicInteger();

    /**
     * Breaker registry: automaton name to the epoch millisecond at which its cooldown lapses. {@link Long#MAX_VALUE} denotes a breaker held open until an explicit rearm, which is the configured behaviour when the cooldown is zero.
     */
    private final Map<String, Long> tripped = new ConcurrentHashMap<>(8);

    /**
     * One immutable binding of armed rules: the per-kind candidate lists in dispatch order and the per-automaton lists in declaration order. Nothing reachable from a published instance is mutated, so readers on any thread see either the previous binding or the next in full.
     */
    private record Bindings(Map<EventKind, List<ArmedRule>> index,
                            Map<String, List<ArmedRule>> byAutomaton,
                            int ruleCount) {
    }

    private final Supplier<List<ArmedRule>> source;
    private volatile Bindings bound;

    /**
     * Creates the engine and binds the rules its source publishes.
     *
     * @param log           diagnostic logger
     * @param source        supplies the armed rules; consulted at construction and on every reload
     * @param resolver      sanction resolver shared with the command surface
     * @param executor      sanction executor shared with the command surface
     * @param messages      localisation service, for simulation reports and resolve failures
     * @param notifications staff notification service
     * @param storage       persistence backend, for the firing log and the arming overlay
     * @param safety        supplies the safety posture, read on every firing
     * @param standards     supplies the standards of proof, read on every gated evasion verdict
     * @param env           guard environment
     * @param sink          supplies the sender a live firing is issued through
     * @param immune        decides whether an account is spared the live effect of an armed automaton; tested on event threads with an account that may be null
     */
    public DispatchEngine(final KernelLogger log,
                          final Supplier<List<ArmedRule>> source,
                          final SanctionResolver resolver,
                          final SanctionExecutor executor,
                          final MessageService messages,
                          final NotificationService notifications,
                          final Storage storage,
                          final Supplier<SafetyConfig> safety,
                          final Supplier<ProofStandards> standards,
                          final GuardEnvironment env,
                          final Supplier<CommandSender> sink,
                          final Predicate<UUID> immune) {
        this.log = log;
        this.resolver = resolver;
        this.executor = executor;
        this.messages = messages;
        this.notifications = notifications;
        this.storage = storage;
        this.safety = safety;
        this.standards = standards;
        this.env = env;
        this.sink = sink;
        this.immune = immune;
        this.throttle = new Throttle(() -> safety.get().throttlePerMin());

        this.source = source;
        this.bound = bind(source.get());
    }

    // ------------------------------------------------------------------
    // Event entry
    // ------------------------------------------------------------------

    /**
     * Handles an incoming event, firing every rule that passes gating.
     *
     * <p>Candidates are tried in descending priority of their automata. When a rule declared {@code exclusive} claims the event, the candidates ordered after it are not gated for this event at all: their windows, sequences, and cooldowns do not observe it. A rule claims an event when its trigger and guard hold and its automaton is not throttled, whether or not its verdict then meets the standard of proof: suppression is decided by the condition of the rule, not by the outcome of its verdict.
     *
     * @param facts the event facts
     */
    public void handle(final EventFacts facts) {
        final List<ArmedRule> candidates = bound.index().get(facts.kind());
        if (candidates == null || candidates.isEmpty()) {
            return;
        }
        final long now = env.now();
        for (final ArmedRule rule : candidates) {
            final Outcome outcome = gate(rule, facts, now, true);
            switch (outcome.decision()) {
                case PASS -> fire(rule, outcome.sanction(), facts, false, outcome.immune(), sink.get());
                case BELOW_STANDARD -> {
                    final Shortfall s = outcome.shortfall();
                    record(rule, facts, FiringRow.Decision.REJECTED, false, null);
                    log.trace("dispatch", "rule '%s' rejected: posterior %.2f below the %.2f standard of %s",
                            rule.qualifiedName(), s.posterior(), s.required(), s.measure());
                }
                case VERDICT_ERROR -> record(rule, facts, FiringRow.Decision.REJECTED, false, null);
                case THROTTLED -> log.warn("dispatch",
                        "automaton '%s' breaker opened after exceeding %d firing(s)/min",
                        rule.automaton(), safety.get().throttlePerMin());
                case GUARD_ERROR -> log.trace("dispatch",
                        "rule '%s' guard errored; treated as unsatisfied", rule.qualifiedName());
                case GUARD_FAIL, WINDOW_WAIT, COOLING, TRIPPED, SUPPRESSED, IMMUNE -> {
                    // The rule did not fire on this event; no action.
                }
            }
            if (rule.plan().exclusive() && claims(outcome.decision())) {
                break;
            }
        }
    }

    /**
     * Simulates an event in forced dry-run and reports the outcome.
     *
     * <p>Every rule is gated without consuming window, sequence, throttle, or breaker state; a passing rule's verdict is resolved and reported through the dry-run path without applying an effect. Candidates ordered after an exclusive rule that claims the event are reported as suppressed and are not gated, as on the live path.
     *
     * @param facts the synthetic event facts
     * @param to    the report recipient
     */
    public void simulate(final EventFacts facts, final CommandSender to) {
        final List<ArmedRule> candidates = bound.index().get(facts.kind());
        messages.send(to, MessageKey.ALAM_SIM_HEADER,
                Arg.s("kind", facts.kind().name()), Arg.s("subject", facts.subjectName()));
        if (candidates == null || candidates.isEmpty()) {
            messages.send(to, MessageKey.ALAM_SIM_EMPTY);
            return;
        }
        final long now = env.now();
        boolean any = false;
        boolean closed = false;
        for (final ArmedRule rule : candidates) {
            if (closed) {
                messages.send(to, MessageKey.ALAM_SIM_SKIP,
                        Arg.s("automaton", rule.automaton()), Arg.s("rule", rule.plan().name()),
                        Arg.s("decision", FireDecision.SUPPRESSED.name()));
                continue;
            }
            final Outcome outcome = gate(rule, facts, now, false);
            if (outcome.decision() == FireDecision.PASS) {
                any = true;
                messages.send(to, MessageKey.ALAM_SIM_FIRE,
                        Arg.s("automaton", rule.automaton()), Arg.s("rule", rule.plan().name()));
                // A simulation is a dry run for everyone; the line tells the operator that a live firing on this target would be one as well.
                if (immune.test(targetOf(outcome.sanction(), facts))) {
                    messages.send(to, MessageKey.ALAM_SIM_IMMUNE);
                }
                fire(rule, outcome.sanction(), facts, true, false, to);
            } else {
                messages.send(to, MessageKey.ALAM_SIM_SKIP,
                        Arg.s("automaton", rule.automaton()), Arg.s("rule", rule.plan().name()),
                        Arg.s("decision", outcome.decision().name()));
                final Shortfall s = outcome.shortfall();
                if (s != null) {
                    messages.send(to, MessageKey.ALAM_SIM_STANDARD,
                            Arg.measure(s.measure().name()),
                            Arg.s("score", String.format(Locale.ROOT, "%.2f", s.posterior())),
                            Arg.s("required", String.format(Locale.ROOT, "%.2f", s.required())));
                }
            }
            closed = rule.plan().exclusive() && claims(outcome.decision());
        }
        if (!any) {
            messages.send(to, MessageKey.ALAM_SIM_EMPTY);
        }
    }

    // ------------------------------------------------------------------
    // Gating
    // ------------------------------------------------------------------

    /** A measure whose standard of proof the posterior of an evasion event does not reach. */
    private record Shortfall(Measure measure, double posterior, double required) {
    }

    /** A gating outcome: the decision; the argument vector once the trigger and the guard hold; the sanction descriptor on a pass; the shortfall on a rejection by the standard; whether a pass is a report on an immune target. */
    private record Outcome(FireDecision decision, List<Value> args, Value.RecordV sanction, Shortfall shortfall,
                           boolean immune) {

        static Outcome of(final FireDecision decision) {
            return new Outcome(decision, null, null, null, false);
        }

        /** The trigger and the guard hold; the verdict is not applied yet. */
        static Outcome held(final List<Value> args) {
            return new Outcome(FireDecision.PASS, args, null, null, false);
        }
    }

    /** Reports whether a decision means the rule claimed the event: its trigger and guard held and its automaton was not throttled. */
    private static boolean claims(final FireDecision decision) {
        return decision == FireDecision.PASS || decision == FireDecision.BELOW_STANDARD
                || decision == FireDecision.VERDICT_ERROR || decision == FireDecision.IMMUNE;
    }

    private Outcome gate(final ArmedRule rule, final EventFacts facts,
                         final long now, final boolean countFiring) {
        if (countFiring && isTripped(rule.automaton())) {
            return Outcome.of(FireDecision.TRIPPED);
        }
        final Outcome held = switch (rule.plan().trigger()) {
            case TriggerPlan.Atomic atomic -> gateSingle(rule, facts, now, countFiring, atomic);
            case TriggerPlan.Cooled cooled -> gateSingle(rule, facts, now, countFiring, cooled);
            case TriggerPlan.Repeated rep -> gateSingle(rule, facts, now, countFiring, rep);
            case TriggerPlan.Sequence seq -> gateSequence(rule, seq, facts, now, countFiring);
        };
        return held.decision() == FireDecision.PASS ? settle(rule, held.args(), facts, countFiring) : held;
    }

    /**
     * Applies the verdict of a rule whose trigger and guard hold, holds it to the standard of proof, and only then takes a unit of the throttle. The order keeps a rejection by the standard from consuming the automaton's limit.
     */
    private Outcome settle(final ArmedRule rule, final List<Value> args, final EventFacts facts,
                           final boolean countFiring) {
        final Value.RecordV sanction;
        try {
            sanction = rule.interp().applyVerdict(rule.plan().verdict(), args, env);
        } catch (final Interp.Failure e) {
            // A faulting verdict takes a unit of the throttle: each fault is logged and recorded, and without the breaker a verdict that faults on every event would do both without bound.
            if (countFiring && !throttleGate(rule)) {
                return Outcome.of(FireDecision.THROTTLED);
            }
            log.warn("dispatch", "rule '%s' verdict failed: %s", rule.qualifiedName(), e.getMessage());
            return Outcome.of(FireDecision.VERDICT_ERROR);
        }
        final Shortfall shortfall = shortfallOf(sanction, facts);
        if (shortfall != null) {
            return new Outcome(FireDecision.BELOW_STANDARD, null, null, shortfall, false);
        }
        if (countFiring && spares(rule, sanction, facts)) {
            // A firing on an immune target is reported instead of applied. It takes no unit of the throttle, so staff cannot open the breaker of an automaton that watches them; the reports are bounded per rule and target instead, since each one is printed, recorded, and sent to staff.
            final String key = rule.automaton() + '|' + rule.plan().name() + '|' + targetOf(sanction, facts);
            return immuneReports.admit(key, env.now(), IMMUNE_REPORT_MS)
                    ? new Outcome(FireDecision.PASS, args, sanction, null, true)
                    : Outcome.of(FireDecision.IMMUNE);
        }
        if (countFiring && !throttleGate(rule)) {
            return Outcome.of(FireDecision.THROTTLED);
        }
        return new Outcome(FireDecision.PASS, args, sanction, null, false);
    }

    /** Holds a verdict on an evasion event to the standard of proof of the measure it asks for; returns null when the standard is met or the event carries no posterior. */
    private Shortfall shortfallOf(final Value.RecordV sanction, final EventFacts facts) {
        if (facts.kind() != EventKind.EVASION || !(facts.field("score") instanceof Number posterior)) {
            return null;
        }
        final Measure sought = Measure.parse(((Value.VariantV) sanction.field("measure")).ctor());
        final double required = standards.get().required(sought);
        return posterior.doubleValue() < required
                ? new Shortfall(sought, posterior.doubleValue(), required) : null;
    }

    /** Reports whether a firing would apply a live effect to an immune target. An automaton that is not armed and a descriptor that forces dry-run apply nothing to anyone, so neither is treated apart. */
    private boolean spares(final ArmedRule rule, final Value.RecordV sanction, final EventFacts facts) {
        if (((Value.VariantV) sanction.field("dry_run")).ctor().equals("Forced")
                || !safety.get().isArmed(rule.automaton())) {
            return false;
        }
        return immune.test(targetOf(sanction, facts));
    }

    /** Returns the account a descriptor targets, or the subject of the event when the descriptor names none; null when neither is known. */
    private static UUID targetOf(final Value.RecordV sanction, final EventFacts facts) {
        if (sanction.field("target") instanceof Value.TextV t && !t.value().isEmpty()) {
            try {
                return UUID.fromString(t.value());
            } catch (final IllegalArgumentException malformed) {
                return null;
            }
        }
        return facts.subject();
    }

    /** Gates a rule over a single event: atomic, cooled, or repeated. The guard is evaluated first, so only an occurrence that satisfies it consumes window or cooldown state. */
    private Outcome gateSingle(final ArmedRule rule, final EventFacts facts, final long now,
                               final boolean countFiring, final TriggerPlan trigger) {
        final Value record = EventAdapter.toRecord(facts, rule.plan().eventShapes()[0]);
        final List<Value> args = List.of(record);

        final Boolean pass = guard(rule, rule.plan().guard(), args);
        if (pass == null) {
            return Outcome.of(FireDecision.GUARD_ERROR);
        }
        if (!pass) {
            return Outcome.of(FireDecision.GUARD_FAIL);
        }
        if (!countFiring) {
            return Outcome.held(args);
        }
        if (trigger instanceof TriggerPlan.Repeated rep
                && !windows.record(trackKey(rule, rep.part(), facts), now, rep.count(), rep.withinMs())) {
            return Outcome.of(FireDecision.WINDOW_WAIT);
        }
        if (trigger instanceof TriggerPlan.Cooled cooled
                && !windows.admit(trackKey(rule, TriggerPlan.Part.SUBJECT, facts), now, cooled.everyMs())) {
            return Outcome.of(FireDecision.COOLING);
        }
        return Outcome.held(args);
    }

    private Outcome gateSequence(final ArmedRule rule, final TriggerPlan.Sequence seq,
                                 final EventFacts facts, final long now,
                                 final boolean countFiring) {
        if (!countFiring) {
            // Simulation admits only an event that would complete the sequence: it must satisfy the final step; no partial state is consulted.
            final int lastIdx = seq.steps().length - 1;
            if (seq.steps()[lastIdx].kind() != facts.kind()) {
                return Outcome.of(FireDecision.WINDOW_WAIT);
            }
            final Boolean pass = stepGuard(rule, lastIdx, facts);
            if (pass == null) {
                return Outcome.of(FireDecision.GUARD_ERROR);
            }
            if (!pass) {
                return Outcome.of(FireDecision.WINDOW_WAIT);
            }
            // Only the completing argument is real; earlier positions are presented as the simulated event's facts under each step shape.
            return Outcome.held(sequenceArgs(rule, List.of(), facts));
        }

        final String key = trackKey(rule, seq.part(), facts);
        final SequenceTracker.Transition transition = sequences.advance(
                key, seq.steps().length, seq.withinMs(), facts,
                (stepIndex, f) -> stepMatches(rule, seq, stepIndex, f), now);
        maybeSweepCaptures();

        switch (transition) {
            case COMPLETED -> {
                final List<EventFacts> captured = captures.remove(key);
                final List<Value> args = sequenceArgs(rule,
                        captured == null ? List.of() : captured, facts);
                final Boolean pass = guard(rule, rule.plan().guard(), args);
                if (pass == null) {
                    return Outcome.of(FireDecision.GUARD_ERROR);
                }
                if (!pass) {
                    return Outcome.of(FireDecision.GUARD_FAIL);
                }
                return Outcome.held(args);
            }
            case ADVANCED -> {
                final List<EventFacts> list = captureList(key);
                synchronized (list) {
                    list.add(facts);
                }
            }
            case RESTARTED -> {
                final List<EventFacts> list = captureList(key);
                synchronized (list) {
                    list.clear();
                    list.add(facts);
                }
            }
            case IDLE -> {
                // The event did not participate; capture state is unchanged.
            }
        }
        return Outcome.of(FireDecision.WINDOW_WAIT);
    }

    private List<EventFacts> captureList(final String key) {
        return captures.computeIfAbsent(key, k -> Collections.synchronizedList(new ArrayList<>(4)));
    }

    private boolean stepMatches(final ArmedRule rule, final TriggerPlan.Sequence seq,
                                final int stepIndex, final EventFacts facts) {
        if (seq.steps()[stepIndex].kind() != facts.kind()) {
            return false;
        }
        final Boolean pass = stepGuard(rule, stepIndex, facts);
        return pass != null && pass;
    }

    private Boolean stepGuard(final ArmedRule rule, final int stepIndex, final EventFacts facts) {
        final TriggerPlan.Sequence seq = (TriggerPlan.Sequence) rule.plan().trigger();
        final Value record = EventAdapter.toRecord(facts, rule.plan().eventShapes()[stepIndex]);
        try {
            return rule.interp().applyGuard(seq.steps()[stepIndex].guard(), List.of(record), env);
        } catch (final Interp.Failure e) {
            return null;
        }
    }

    /** Builds the full argument vector of a sequence rule. */
    private List<Value> sequenceArgs(final ArmedRule rule, final List<EventFacts> captured,
                                     final EventFacts completing) {
        final RulePlan plan = rule.plan();
        final int n = plan.eventShapes().length;
        final List<Value> args = new ArrayList<>(n);
        // The captured list may be mutated concurrently by another partition writer only in pathological key collision; a snapshot under its monitor keeps the vector internally consistent.
        final List<EventFacts> snapshot;
        synchronized (captured) {
            snapshot = List.copyOf(captured);
        }
        for (int i = 0; i < n; i++) {
            final EventFacts facts = i < snapshot.size() ? snapshot.get(i) : completing;
            args.add(EventAdapter.toRecord(facts, plan.eventShapes()[i]));
        }
        return args;
    }

    private Boolean guard(final ArmedRule rule, final Value guard, final List<Value> args) {
        try {
            return rule.interp().applyGuard(guard, args, env);
        } catch (final Interp.Failure e) {
            return null;
        }
    }

    private boolean throttleGate(final ArmedRule rule) {
        if (throttle.tryAcquire(rule.automaton(), env.now())) {
            return true;
        }
        trip(rule.automaton());
        return false;
    }

    private static String trackKey(final ArmedRule rule, final TriggerPlan.Part part,
                                   final EventFacts facts) {
        final String partition = switch (part.kind()) {
            case SUBJECT -> String.valueOf(facts.subject());
            case GLOBAL -> "*";
            case FIELD -> String.valueOf(facts.field(part.field()));
        };
        return rule.automaton() + '|' + rule.plan().name() + '|' + partition;
    }

    private void maybeSweepCaptures() {
        if (captureOps.incrementAndGet() % CAPTURE_SWEEP_EVERY != 0) {
            return;
        }
        captures.keySet().removeIf(key -> sequences.stepOf(key) == 0);
    }

    // ------------------------------------------------------------------
    // Breaker lifecycle
    // ------------------------------------------------------------------

    private void trip(final String automaton) {
        final long cooldown = safety.get().cooldownMs();
        final long until = cooldown == 0L
                ? Long.MAX_VALUE : env.now() + cooldown;
        tripped.put(automaton, until);
    }

    /**
     * Reports whether an automaton's breaker is open, closing a breaker whose cooldown has lapsed as a side effect.
     *
     * @param automaton the automaton name
     * @return {@code true} when the breaker is open
     */
    public boolean isTripped(final String automaton) {
        final Long until = tripped.get(automaton);
        if (until == null) {
            return false;
        }
        if (until <= env.now()) {
            tripped.remove(automaton, until);
            log.info("dispatch", "automaton '%s' breaker cooldown lapsed", automaton);
            return false;
        }
        return true;
    }

    /**
     * Returns the epoch millisecond at which an automaton's breaker cooldown lapses.
     *
     * @param automaton the automaton name
     * @return the lapse timestamp, {@link Long#MAX_VALUE} for a breaker held open until an explicit rearm, or zero when the breaker is closed
     */
    public long trippedUntil(final String automaton) {
        final Long until = tripped.get(automaton);
        return until == null ? 0L : until;
    }

    /**
     * Closes the breaker of an automaton.
     *
     * @param automaton the automaton name
     * @return {@code true} when a breaker was open and has been closed
     */
    public boolean rearm(final String automaton) {
        return tripped.remove(automaton) != null;
    }

    /**
     * Closes every open breaker.
     *
     * @return the number of breakers closed
     */
    public int rearmAll() {
        final int n = tripped.size();
        tripped.clear();
        return n;
    }

    // ------------------------------------------------------------------
    // Rebinding
    // ------------------------------------------------------------------

    /** Builds a binding from a rule list. */
    private static Bindings bind(final List<ArmedRule> rules) {
        final Map<EventKind, List<ArmedRule>> byKind = new EnumMap<>(EventKind.class);
        final Map<String, List<ArmedRule>> owners = new LinkedHashMap<>(8);
        for (final ArmedRule rule : rules) {
            for (final EventKind kind : rule.plan().eventKinds()) {
                final List<ArmedRule> bucket = byKind.computeIfAbsent(kind, k -> new ArrayList<>());
                // A sequence names one kind once per step that observes it. The rule is indexed once per kind: indexed twice, a single event would advance the same partial match twice.
                if (bucket.isEmpty() || bucket.get(bucket.size() - 1) != rule) {
                    bucket.add(rule);
                }
            }
            owners.computeIfAbsent(rule.automaton(), k -> new ArrayList<>()).add(rule);
        }
        // Candidates are ordered here, once per binding, so the event path never sorts. The sort is stable: rules of equal priority keep their load order.
        for (final List<ArmedRule> bucket : byKind.values()) {
            bucket.sort(Comparator.comparingInt(ArmedRule::priority).reversed());
        }
        return new Bindings(byKind, owners, rules.size());
    }

    /**
     * Replaces the armed rule set.
     *
     * <p>The new binding is published by a single volatile write. Window, sequence, and capture state is kept for a rule that exists under the same automaton and name with a trigger of the same shape, and dropped for every other key: state accrued under another count, span, or step list is not meaningful to the new definition. Breakers and throttle history are keyed by automaton name and are kept.
     *
     * @param rules the rules to bind
     */
    public void rebind(final List<ArmedRule> rules) {
        final Map<String, TriggerPlan> before = new HashMap<>();
        for (final List<ArmedRule> owned : bound.byAutomaton().values()) {
            for (final ArmedRule rule : owned) {
                before.put(keyPrefix(rule), rule.plan().trigger());
            }
        }
        final Set<String> retained = new HashSet<>();
        for (final ArmedRule rule : rules) {
            final TriggerPlan previous = before.get(keyPrefix(rule));
            if (previous != null && sameShape(previous, rule.plan().trigger())) {
                retained.add(keyPrefix(rule));
            }
        }
        this.bound = bind(rules);

        final Predicate<String> dropped = key -> {
            final int second = key.indexOf('|', key.indexOf('|') + 1);
            return second < 0 || !retained.contains(key.substring(0, second + 1));
        };
        final int windowsDropped = windows.evictWhere(dropped);
        final int sequencesDropped = sequences.evictWhere(dropped);
        captures.keySet().removeIf(dropped);
        log.info("dispatch", "rebound: %d rule(s) armed; %d window and %d sequence partition(s) reset",
                rules.size(), windowsDropped, sequencesDropped);
    }

    /** Returns the tracking-key prefix shared by every partition of a rule. */
    private static String keyPrefix(final ArmedRule rule) {
        return rule.automaton() + '|' + rule.plan().name() + '|';
    }

    /** Reports whether tracking state accrued under one trigger is valid under another. Sequences compare by span, partitioning, and step kinds; their guards are closures and are not comparable. */
    private static boolean sameShape(final TriggerPlan a, final TriggerPlan b) {
        if (a instanceof TriggerPlan.Sequence x && b instanceof TriggerPlan.Sequence y) {
            if (x.withinMs() != y.withinMs() || !x.part().equals(y.part())
                    || x.steps().length != y.steps().length) {
                return false;
            }
            for (int i = 0; i < x.steps().length; i++) {
                if (x.steps()[i].kind() != y.steps()[i].kind()) {
                    return false;
                }
            }
            return true;
        }
        return a.equals(b);
    }

    @Override
    public String reloadTag() {
        return "dispatch";
    }

    /**
     * Rebinds the engine to the rules its source currently publishes and refreshes the arming overlay from storage, so a decision recorded by another instance sharing the backend takes effect.
     */
    @Override
    public void reload() {
        rebind(source.get());
        storage.loadArming().whenComplete((rows, err) -> {
            if (err != null) {
                log.warn("dispatch", "arming overlay refresh failed: %s", err.getMessage());
                return;
            }
            safety.get().overlay().replace(rows);
        });
    }

    // ------------------------------------------------------------------
    // Firing
    // ------------------------------------------------------------------

    /** Materialises a gated sanction descriptor and drives it through the resolver and the executor. */
    private void fire(final ArmedRule rule, final Value.RecordV sanction, final EventFacts facts,
                      final boolean simulate, final boolean immuneTarget, final CommandSender issuer) {
        final SanctionMaterializer.Materialized m =
                SanctionMaterializer.materialize(sanction, facts);

        // One snapshot serves the whole firing, so the arming decision and the grants checked below belong to the same configuration across a reload.
        final SafetyConfig posture = safety.get();
        final boolean dryRun = simulate || m.forcedDryRun() || !posture.isArmed(rule.automaton()) || immuneTarget;
        final ParsedCommand command = withPosture(m, dryRun, posture);

        // The observer correlates the executor's terminal outcome with this firing, which is the only point at which both the rule identity and the resulting sanction identifier are known.
        final SanctionExecutor.IssueObserver observer = simulate
                ? SanctionExecutor.IssueObserver.NONE
                : new SanctionExecutor.IssueObserver() {
            @Override
            public void onIssued(final long banId, final boolean wasDryRun) {
                record(rule, facts,
                        wasDryRun ? FiringRow.Decision.DRY_RUN : FiringRow.Decision.ISSUED,
                        wasDryRun, banId > 0L ? banId : null);
                if (!wasDryRun || immuneTarget) {
                    // A firing held to dry-run by immunity is the one dry run staff are told about: it means an armed rule matched one of their own.
                    notifications.dispatch(List.of(), wasDryRun ? MessageKey.NOTIFY_IMMUNE : MessageKey.NOTIFY_DISPATCH,
                            Arg.s("automaton", rule.automaton()),
                            Arg.s("rule", rule.plan().name()),
                            Arg.s("event", facts.kind().name()),
                            Arg.s("subject", facts.subjectName()));
                }
            }

            @Override
            public void onRejected(final String reason) {
                record(rule, facts, FiringRow.Decision.REJECTED, dryRun, null);
                log.trace("dispatch", "rule '%s' rejected: %s",
                        rule.qualifiedName(), reason);
            }
        };

        try {
            // The dry-run directive is the engine's own posture and only removes effect, so it is admitted without a grant; every other node stays bounded by the system actor.
            final ResolvedSanction resolved = resolver.resolve(command,
                    node -> node.equals("minutiae.annotation.dry-run") || posture.systemActor().has(node),
                    SanctionResolver.Origin.AUTOMATON);
            executor.execute(resolved, issuer, observer);
        } catch (final ResolveException e) {
            if (e.hasKey()) {
                messages.send(issuer, e.key(), e.args());
            } else {
                messages.send(issuer, MessageKey.ERROR_RESOLVE, Arg.s("error", e.getMessage()));
            }
            if (!simulate) {
                record(rule, facts, FiringRow.Decision.REJECTED, dryRun, null);
            }
        } catch (final RuntimeException e) {
            log.warn("dispatch", "rule '%s' failed during firing: %s",
                    rule.qualifiedName(), e.getMessage());
            if (!simulate) {
                record(rule, facts, FiringRow.Decision.REJECTED, dryRun, null);
            }
        }
    }

    /**
     * Applies the engine's posture to a materialised command: system attribution when the descriptor requests it and the actor holds the attribution grant, and the dry-run directive when the firing is not live. The materialised annotation list is copied, never mutated.
     */
    private ParsedCommand withPosture(final SanctionMaterializer.Materialized m,
                                      final boolean dryRun, final SafetyConfig posture) {
        final ParsedCommand base = m.command();
        final List<RawAnnotation> annotations = new ArrayList<>(base.annotations());
        if (m.systemAttribution() && posture.systemActor().name() != null
                && posture.systemActor().has("minutiae.annotation.as")) {
            annotations.add(new RawAnnotation(false, "as",
                    List.of(posture.systemActor().name()), Map.of()));
        }
        if (dryRun) {
            boolean present = false;
            for (final RawAnnotation a : annotations) {
                if (a.name().equals("dry-run")) {
                    present = true;
                    break;
                }
            }
            if (!present) {
                annotations.add(new RawAnnotation(false, "dry-run", List.of(), Map.of()));
            }
        }
        return new ParsedCommand(base.target(), base.layoutKey(),
                List.copyOf(annotations), base.overrides());
    }

    /**
     * Persists one firing outcome. A failure is logged and absorbed: the forensic record is not worth aborting an already-applied sanction.
     */
    private void record(final ArmedRule rule, final EventFacts facts,
                        final FiringRow.Decision decision, final boolean dryRun,
                        final Long banId) {
        storage.recordFiring(new FiringRow(
                        rule.automaton(), rule.plan().name(), facts.kind().name(),
                        facts.subject() == null ? null : facts.subject().toString(),
                        decision.name(), dryRun, banId, env.now()))
                .exceptionally(err -> {
                    log.warn("dispatch", "firing record failed for '%s': %s",
                            rule.qualifiedName(), err.getMessage());
                    return null;
                });
    }

    // ------------------------------------------------------------------
    // Inspection
    // ------------------------------------------------------------------

    /** Returns the armed rules bound to an event kind. */
    public List<ArmedRule> rulesFor(final EventKind kind) {
        return bound.index().getOrDefault(kind, List.of());
    }

    /** Returns the armed rules owned by an automaton, in declaration order. */
    public List<ArmedRule> rulesOf(final String automaton) {
        return bound.byAutomaton().getOrDefault(automaton, List.of());
    }

    /** Returns every automaton name, in first-encounter order. */
    public Set<String> automata() {
        return new LinkedHashSet<>(bound.byAutomaton().keySet());
    }

    /** Returns the total number of armed rules. */
    public int ruleCount() {
        return bound.ruleCount();
    }

    /** Returns the safety configuration in effect. */
    public SafetyConfig safety() {
        return safety.get();
    }
}