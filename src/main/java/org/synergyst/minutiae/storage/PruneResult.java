package org.synergyst.minutiae.storage;

/**
 * Row counts removed by one retention prune.
 *
 * @param signals     fingerprint signal rows removed
 * @param transcripts chat transcript rows removed
 * @param sessions    session interval rows removed
 * @param audit       audit entry rows removed
 * @param firings     automaton firing rows removed
 * @param addresses   address history rows removed
 */
public record PruneResult(int signals,
                          int transcripts,
                          int sessions,
                          int audit,
                          int firings,
                          int addresses) {

    /** The empty result. */
    public static final PruneResult NONE = new PruneResult(0, 0, 0, 0, 0, 0);

    /** Returns the total number of rows removed. */
    public int total() {
        return signals + transcripts + sessions + audit + firings + addresses;
    }

    /** Reports whether the prune removed any row. */
    public boolean mutated() {
        return total() > 0;
    }
}