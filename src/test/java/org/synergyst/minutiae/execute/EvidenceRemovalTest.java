package org.synergyst.minutiae.execute;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.execute.EvidenceRemoval.Verdict;
import org.synergyst.minutiae.rank.RankConfig;
import org.synergyst.minutiae.storage.EvidenceRow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class EvidenceRemovalTest {

    private static final RankConfig RANKS = new RankConfig(
            new String[]{"administrator", "senior", "moderator", "helper"},
            new String[]{"p.a", "p.s", "p.m", "p.h"}, "staff", "console");

    private static EvidenceRow by(final String author, final String rank) {
        return new EvidenceRow(1L, 1L, "https://example.org/a", "", author, 1L, rank);
    }

    private static Verdict decide(final EvidenceRow row, final String actor, final String rank,
                                  final boolean own, final boolean foreign) {
        return EvidenceRemoval.decide(row, actor, rank, own, foreign, RANKS);
    }

    @Test
    void ladderOrdersConsoleListedDefaultAndUnlistedRanks() {
        assertTrue(RANKS.outranks("console", "administrator"));
        assertTrue(RANKS.outranks("administrator", "senior"));
        assertTrue(RANKS.outranks("helper", "staff"));
        assertFalse(RANKS.outranks("senior", "senior"));
        // A rank the ladder no longer lists, and a record made without one, yield only to the console.
        assertFalse(RANKS.outranks("administrator", "retired"));
        assertFalse(RANKS.outranks("administrator", ""));
        assertTrue(RANKS.outranks("console", "retired"));
    }

    @Test
    void ownRecordNeedsOnlyTheOwnGrant() {
        assertEquals(Verdict.ALLOWED, decide(by("Ann", "helper"), "Ann", "helper", true, false));
        assertEquals(Verdict.OWN_GRANT_MISSING, decide(by("Ann", "helper"), "Ann", "administrator", false, true));
    }

    @Test
    void foreignRecordNeedsTheGrantAndAStrictlySeniorRank() {
        assertEquals(Verdict.FOREIGN_GRANT_MISSING, decide(by("Ann", "helper"), "Bob", "administrator", true, false));
        assertEquals(Verdict.ALLOWED, decide(by("Ann", "moderator"), "Bob", "senior", false, true));
        assertEquals(Verdict.ALLOWED, decide(by("Ann", "helper"), "Bob", "senior", false, true));
        assertEquals(Verdict.OUTRANKED, decide(by("Ann", "administrator"), "Bob", "senior", true, true));
        assertEquals(Verdict.OUTRANKED, decide(by("Ann", "senior"), "Bob", "senior", true, true));
    }

    @Test
    void consoleRemovesAnyForeignRecord() {
        assertEquals(Verdict.ALLOWED, decide(by("Ann", "administrator"), "CONSOLE", "console", true, true));
        assertEquals(Verdict.ALLOWED, decide(by("Ann", ""), "CONSOLE", "console", true, true));
        assertEquals(Verdict.OUTRANKED, decide(by("CONSOLE", "console"), "Bob", "administrator", true, true));
    }
}