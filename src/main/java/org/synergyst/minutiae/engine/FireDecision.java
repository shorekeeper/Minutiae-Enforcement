package org.synergyst.minutiae.engine;

/**
 * Outcome of gating a rule against an event.
 */
public enum FireDecision {

    /** The rule fires: its trigger and guard hold, its verdict meets the standard of proof, and the throttle admitted the firing. */
    PASS,

    /** The rule's guard was not satisfied. */
    GUARD_FAIL,

    /** The guard evaluation raised an error and was treated as unsatisfied. */
    GUARD_ERROR,

    /** The automaton's per-minute throttle rejected the firing. */
    THROTTLED,

    /** The recurrence window has not yet accrued enough occurrences to fire. */
    WINDOW_WAIT,

    /** The subject already had an admitted occurrence within the span of a cooled trigger. */
    COOLING,

    /**
     * The owning automaton's breaker is open after a prior throttle breach. The breaker closes when its cooldown lapses, or on an explicit rearm.
     */
    TRIPPED,

    /** The posterior carried by an evasion event does not reach the standard of proof of the measure the verdict asks for. The rejection consumes no unit of the throttle. */
    BELOW_STANDARD,

    /** The verdict evaluation raised an error; no sanction descriptor exists to fire. */
    VERDICT_ERROR,

    /** A simulated candidate ordered after an exclusive rule that claimed the event; it was not gated. */
    SUPPRESSED,

    /** The target of the sanction is immune and a firing of the same rule on the same target was reported within the reporting span; nothing is fired or recorded. */
    IMMUNE
}