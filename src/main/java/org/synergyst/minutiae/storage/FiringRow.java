package org.synergyst.minutiae.storage;

/**
 * Persistence projection of one automaton firing.
 *
 * <p>A firing is recorded once its outcome is known, so the row carries the
 * terminal disposition rather than an intermediate gating decision. Non-firing
 * gate outcomes are not persisted: they occur at event frequency and carry no
 * forensic value.
 *
 * @param automaton owning automaton name
 * @param rule      rule name
 * @param event     triggering event kind name
 * @param subject   subject account UUID string, or null when unknown
 * @param decision  terminal disposition
 * @param dryRun    whether the firing applied no effect
 * @param banId     issued sanction identifier, or null
 * @param ts        firing timestamp in epoch milliseconds
 */
public record FiringRow(String automaton,
                        String rule,
                        String event,
                        String subject,
                        String decision,
                        boolean dryRun,
                        Long banId,
                        long ts) {

    /** Terminal disposition of a firing. */
    public enum Decision {

        /** A sanction was persisted and applied. */
        ISSUED,

        /** The plan resolved and reported without applying an effect. */
        DRY_RUN,

        /** The verdict or the resolver rejected the firing. */
        REJECTED
    }
}