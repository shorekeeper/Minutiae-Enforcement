package org.synergyst.minutiae.execute;

import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.resolve.ResolvedSanction;
import org.synergyst.minutiae.storage.Precedent;
import org.synergyst.minutiae.time.DurationSpec;

import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Computes the term of a sanction from its resolved description, its effective measure, and the consulted precedent.
 *
 * <p>The computation is a pure function of its three inputs and of two policy values, the escalation policy and the provisional cap, each read once per computation. For a temporal measure it selects the base: the ladder rung indexed by the prior sanction count when escalation is engaged and no explicit duration overrides it, the resolved duration otherwise. Recidivism within an active probation window aggravates the rung: it advances the index by one in step mode, or scales the selected finite rung in multiplier mode. The base is then raised to the minimum-duration floor when one is declared, and a provisional hold is cut to the configured cap. A permanent measure yields the permanent term and an instantaneous measure the zero span, whatever the description carries.
 *
 * <p>The result carries the decision inputs recorded in the sanction trace alongside the final duration, so the trace and the applied term cannot diverge. Instances hold no mutable state and are safe for concurrent use.
 */
public final class DurationCalculator {

    /**
     * The computed term of a sanction.
     *
     * @param duration    final duration after the floor and the provisional cap
     * @param escalated   whether precedent or probation raised the base above the first rung of the ladder; a first offence taken from the first rung is not escalated
     * @param ladderIndex ladder rung selected, or {@code -1} when the ladder was not consulted
     * @param baseMs      base duration in milliseconds before the floor and the cap, {@code -1} for permanent, {@code 0} for a measure without a span
     */
    public record Term(DurationSpec duration, boolean escalated, int ladderIndex, long baseMs) {

        public Term {
            Objects.requireNonNull(duration, "duration");
        }

        /** Returns the final duration in milliseconds, {@code -1} for permanent. */
        public long finalMs() {
            return duration.permanent() ? -1L : duration.millis();
        }
    }

    private final Supplier<EscalationConfig> escalation;
    private final LongSupplier provisionalMaxMs;

    /**
     * Creates the calculator over a policy read at each computation.
     *
     * @param escalation       supplies the policy governing how a probation window aggravates a rung
     * @param provisionalMaxMs supplies the cap applied to a provisional hold in milliseconds, or zero for none
     */
    public DurationCalculator(final Supplier<EscalationConfig> escalation, final LongSupplier provisionalMaxMs) {
        this.escalation = Objects.requireNonNull(escalation, "escalation");
        this.provisionalMaxMs = Objects.requireNonNull(provisionalMaxMs, "provisionalMaxMs");
    }

    /**
     * Creates the calculator over a policy that does not change.
     *
     * @param escalation       policy governing how a probation window aggravates a rung
     * @param provisionalMaxMs cap applied to a provisional hold in milliseconds, or zero for none
     */
    public DurationCalculator(final EscalationConfig escalation, final long provisionalMaxMs) {
        this(() -> escalation, () -> provisionalMaxMs);
        Objects.requireNonNull(escalation, "escalation");
    }

    /**
     * Computes the term of a sanction.
     *
     * @param r         the resolved sanction; for a temporal measure its duration is non-null, which the resolver guarantees
     * @param measure   the effective measure, after any warn-first downgrade
     * @param precedent the consulted precedent
     * @return the computed term
     */
    public Term compute(final ResolvedSanction r, final Measure measure, final Precedent precedent) {
        final Term natural = switch (measure.temporal()) {
            case PERMANENT -> new Term(DurationSpec.PERMANENT, false, -1, 0L);
            case INSTANTANEOUS -> new Term(DurationSpec.ZERO, false, -1, 0L);
            // The policy is taken once, so the rung selection and its aggravation follow the same mode across a reload.
            case TEMPORAL -> temporal(r, precedent, escalation.get());
        };
        return capped(r, natural, provisionalMaxMs.getAsLong());
    }

    /**
     * Derives the expiry timestamp of a term.
     *
     * @param duration the final duration
     * @param issuedAt the issue timestamp in epoch milliseconds, possibly backdated
     * @param measure  the effective measure
     * @return the expiry in epoch milliseconds, or zero for a permanent term and for an instantaneous measure
     */
    public static long expiresAt(final DurationSpec duration, final long issuedAt, final Measure measure) {
        if (duration.permanent() || measure.temporal() == Measure.Temporal.INSTANTANEOUS) {
            return 0L;
        }
        return issuedAt + duration.millis();
    }

    /**
     * Derives the start of a term appended to the term the subject is under.
     *
     * @param issuedAt       the issue timestamp in epoch milliseconds, possibly backdated
     * @param precedingUntil the end of the term being followed in epoch milliseconds, or zero when there is none
     * @return the start in epoch milliseconds, or zero when the term runs from the issue time because nothing ahead of it is left to follow
     */
    public static long startsAt(final long issuedAt, final long precedingUntil) {
        return precedingUntil > issuedAt ? precedingUntil : 0L;
    }

    private static Term temporal(final ResolvedSanction r, final Precedent precedent, final EscalationConfig policy) {
        final List<DurationSpec> ladder = r.escalation();
        final boolean escalating = r.flags().escalate() && !r.durationOverridden() && !ladder.isEmpty();
        final int index = escalating ? rungOf(precedent, ladder.size(), policy) : -1;
        final DurationSpec base = escalating ? aggravated(ladder.get(index), precedent, policy) : r.duration();
        final long baseMs = base.permanent() ? -1L : base.millis();
        // The floor raises a finite base only; a permanent rung already exceeds any floor.
        final DurationSpec floor = r.windows().tariff();
        final boolean floored = floor != null && !base.permanent() && base.millis() < floor.millis();
        // The ladder being consulted is not an escalation by itself: the flag is set only when the selected rung lies past the first or was scaled within probation.
        final boolean raised = escalating && (index > 0 || !base.equals(ladder.get(index)));
        return new Term(floored ? floor : base, raised, index, baseMs);
    }

    /** Selects the ladder rung: the prior sanction count, one further within probation in step mode, clamped to the last rung. */
    private static int rungOf(final Precedent precedent, final int rungs, final EscalationConfig policy) {
        final int step = precedent.inProbation() && policy.probationStep() ? 1 : 0;
        return Math.min(precedent.priorSanctions() + step, rungs - 1);
    }

    /** Scales a finite rung within probation in multiplier mode; step mode has already advanced the index instead. */
    private static DurationSpec aggravated(final DurationSpec rung, final Precedent precedent,
                                           final EscalationConfig policy) {
        if (!precedent.inProbation() || policy.probationStep() || rung.permanent()) {
            return rung;
        }
        return new DurationSpec(Math.round(rung.millis() * policy.probationMultiplier()), false);
    }

    private static Term capped(final ResolvedSanction r, final Term term, final long capMs) {
        final DurationSpec d = term.duration();
        // A provisional hold precedes a decision, so it is never left open-ended: a longer or permanent term is cut to the configured cap. A cap of zero disables the cut.
        final boolean over = r.flags().provisional() && capMs > 0L
                && (d.permanent() || d.millis() > capMs);
        return over
                ? new Term(new DurationSpec(capMs, false), term.escalated(), term.ladderIndex(), term.baseMs())
                : term;
    }
}