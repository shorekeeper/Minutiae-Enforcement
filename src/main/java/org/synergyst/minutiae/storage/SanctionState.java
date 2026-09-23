package org.synergyst.minutiae.storage;

/**
 * Expiry-aware lifecycle state of a sanction.
 *
 * <p>The persisted {@code active} flag is advanced by the periodic expiry sweep,
 * so between a sanction's expiry and the next sweep the flag remains set while
 * the sanction is no longer in force. Every display path therefore derives state
 * through this projection rather than reading the flag directly, which keeps the
 * reported state and the reported remaining duration consistent.
 *
 * <p>States are mutually exclusive and resolved in precedence order: a lift
 * overrides every temporal consideration, a deferral overrides activity, and
 * elapsed expiry overrides the stale flag.
 */
public enum SanctionState {

    /** The sanction was lifted; the lift kind governs its precedent effect. */
    LIFTED,

    /** In force. */
    ACTIVE,

    /** Recorded but deferred; activates when its stay window elapses. */
    STAYED,

    /** Recorded but deferred; activates on recidivism within its window. */
    SUSPENDED,

    /** In force until its expiry, which has elapsed. */
    EXPIRED,

    /** Not in force and not deferred: an instantaneous measure, or swept. */
    INACTIVE;

    /**
     * Derives the state of a sanction at a point in time.
     *
     * @param view the sanction
     * @param now  the reference time in epoch milliseconds
     * @return the derived state
     */
    public static SanctionState of(final SanctionView view, final long now) {
        if (view.liftedAt() != 0L) {
            return LIFTED;
        }
        // A deferred sanction is reported by its deferral rather than by the
        // active flag, which is zero for both deferral classes.
        if (view.suspended() == 1) {
            return SUSPENDED;
        }
        if (view.stayed() == 1) {
            return STAYED;
        }
        if (view.active() == 1) {
            // A zero expiry denotes a permanent sanction; any other value that
            // has passed means the sweep has not yet cleared the flag.
            return view.expiresAt() != 0L && view.expiresAt() <= now ? EXPIRED : ACTIVE;
        }
        return INACTIVE;
    }
}