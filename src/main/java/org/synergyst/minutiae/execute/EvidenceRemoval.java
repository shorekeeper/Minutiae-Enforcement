package org.synergyst.minutiae.execute;

import org.synergyst.minutiae.rank.RankConfig;
import org.synergyst.minutiae.storage.EvidenceRow;

/**
 * Decides whether a sender may remove an evidence record.
 *
 * <p>A record belongs to the sender that added it. Removing one's own record takes the own-removal grant. Removing another's takes the foreign-removal grant and a rank strictly senior to the rank its author held when adding it; the rank is read from the record, since the author need not be online, or hold the same rank, at removal time. The decision is a pure function of its arguments.
 */
public final class EvidenceRemoval {

    /** Permission node allowing removal of evidence the sender added. */
    public static final String PERMISSION_OWN = "minutiae.evidence.remove.own";

    /** Permission node allowing removal of evidence added by a sender of junior rank. */
    public static final String PERMISSION_FOREIGN = "minutiae.evidence.remove.foreign";

    /** Outcome of the decision. */
    public enum Verdict {

        /** The removal is admitted. */
        ALLOWED,

        /** The record is the sender's own and the own-removal grant is missing. */
        OWN_GRANT_MISSING,

        /** The record is another's and the foreign-removal grant is missing. */
        FOREIGN_GRANT_MISSING,

        /** The record is another's and its author's rank is not junior to the sender's. */
        OUTRANKED
    }

    private EvidenceRemoval() {
    }

    /**
     * Decides a removal.
     *
     * @param row       the evidence record
     * @param actor     name of the removing sender
     * @param actorRank rank identifier of the removing sender
     * @param own       whether the sender holds the own-removal grant
     * @param foreign   whether the sender holds the foreign-removal grant
     * @param ranks     the rank ladder
     * @return the verdict
     */
    public static Verdict decide(final EvidenceRow row, final String actor, final String actorRank,
                                 final boolean own, final boolean foreign, final RankConfig ranks) {
        if (row.addedBy().equals(actor)) {
            return own ? Verdict.ALLOWED : Verdict.OWN_GRANT_MISSING;
        }
        // The grant is tested first: a sender without it learns that the capability is missing, not how the ranks compare.
        if (!foreign) {
            return Verdict.FOREIGN_GRANT_MISSING;
        }
        return ranks.outranks(actorRank, row.addedRank()) ? Verdict.ALLOWED : Verdict.OUTRANKED;
    }
}