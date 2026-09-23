package org.synergyst.minutiae.storage;

/**
 * Aggregate firing counters for one automaton.
 *
 * @param automaton automaton name
 * @param issued    firings that applied an effect
 * @param dryRun    firings evaluated without effect
 * @param rejected  firings rejected by the verdict or the resolver
 * @param lastFired timestamp of the most recent firing, or zero when none
 */
public record AutomatonStat(String automaton,
                            int issued,
                            int dryRun,
                            int rejected,
                            long lastFired) {

    /** Returns the total number of recorded firings. */
    public int total() {
        return issued + dryRun + rejected;
    }
}