package org.synergyst.minutiae.execute;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.resolve.ResolvedSanction;
import org.synergyst.minutiae.storage.Precedent;
import org.synergyst.minutiae.time.DurationSpec;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DurationCalculatorTest {

    private static final long HOUR = 3_600_000L;
    private static final long DAY = 24L * HOUR;

    private static final List<DurationSpec> LADDER = List.of(d("1h"), d("1d"), d("7d"));
    private static final List<DurationSpec> NO_LADDER = List.of();

    private static final DurationCalculator STEP = new DurationCalculator(new EscalationConfig(true, 2.0d), DAY);
    private static final DurationCalculator MULTIPLIER = new DurationCalculator(new EscalationConfig(false, 2.0d), DAY);

    private static DurationSpec d(final String raw) {
        return DurationSpec.parse(raw);
    }

    private static Precedent prior(final int sanctions, final boolean probation) {
        return new Precedent(sanctions, 0, probation);
    }

    /** Builds a resolved sanction carrying only the fields the calculator reads. */
    private static ResolvedSanction sanction(final Measure measure, final DurationSpec duration,
                                             final boolean overridden, final List<DurationSpec> ladder,
                                             final boolean escalate, final DurationSpec floor,
                                             final boolean provisional) {
        return new ResolvedSanction("Bob", null, measure, "P.2.1", List.of(), null, duration, overridden, ladder,
                0L, Map.of(), 0, 0L, 0L,
                new ResolvedSanction.Windows(null, null, null, null, null, null, null, floor),
                ResolvedSanction.Attribution.NONE,
                new ResolvedSanction.Flags(false, provisional, true, false, escalate, false));
    }

    private static ResolvedSanction laddered(final List<DurationSpec> ladder) {
        return sanction(Measure.MUTE, d("1h"), false, ladder, true, null, false);
    }

    @Test
    void ladderRungFollowsPriorSanctionsAndClampsToTheLast() {
        final DurationCalculator.Term first = STEP.compute(laddered(LADDER), Measure.MUTE, prior(0, false));
        assertEquals(d("1h"), first.duration());
        assertEquals(0, first.ladderIndex());
        assertEquals(HOUR, first.baseMs());

        assertEquals(d("1d"), STEP.compute(laddered(LADDER), Measure.MUTE, prior(1, false)).duration());

        final DurationCalculator.Term clamped = STEP.compute(laddered(LADDER), Measure.MUTE, prior(9, false));
        assertEquals(d("7d"), clamped.duration());
        assertEquals(2, clamped.ladderIndex());
    }

    @Test
    void firstRungWithoutProbationIsNotAnEscalation() {
        assertFalse(STEP.compute(laddered(LADDER), Measure.MUTE, prior(0, false)).escalated());
        assertFalse(MULTIPLIER.compute(laddered(LADDER), Measure.MUTE, prior(0, false)).escalated());
        assertTrue(STEP.compute(laddered(LADDER), Measure.MUTE, prior(1, false)).escalated());
    }

    @Test
    void stepModeAdvancesOneRungWithinProbation() {
        final DurationCalculator.Term term = STEP.compute(laddered(LADDER), Measure.MUTE, prior(0, true));
        assertEquals(d("1d"), term.duration());
        assertEquals(1, term.ladderIndex());
        assertTrue(term.escalated());
        assertEquals(2, STEP.compute(laddered(LADDER), Measure.MUTE, prior(2, true)).ladderIndex());
    }

    @Test
    void multiplierModeScalesTheSelectedRungWithinProbation() {
        final DurationCalculator.Term term = MULTIPLIER.compute(laddered(LADDER), Measure.MUTE, prior(0, true));
        assertEquals(d("2h"), term.duration());
        assertEquals(0, term.ladderIndex());
        assertEquals(2L * HOUR, term.baseMs());
        assertTrue(term.escalated());

        assertEquals(d("1h"), MULTIPLIER.compute(laddered(LADDER), Measure.MUTE, prior(0, false)).duration());
    }

    @Test
    void permanentRungIsNeitherScaledNorFloored() {
        final List<DurationSpec> ladder = List.of(d("1h"), DurationSpec.PERMANENT);
        final ResolvedSanction r = sanction(Measure.MUTE, d("1h"), false, ladder, true, d("6h"), false);
        final DurationCalculator.Term term = MULTIPLIER.compute(r, Measure.MUTE, prior(1, true));
        assertTrue(term.duration().permanent());
        assertEquals(-1L, term.baseMs());
        assertEquals(-1L, term.finalMs());
    }

    @Test
    void explicitDurationDisengagesTheLadder() {
        final ResolvedSanction r = sanction(Measure.MUTE, d("3h"), true, LADDER, true, null, false);
        final DurationCalculator.Term term = STEP.compute(r, Measure.MUTE, prior(2, true));
        assertEquals(d("3h"), term.duration());
        assertFalse(term.escalated());
        assertEquals(-1, term.ladderIndex());
        assertEquals(3L * HOUR, term.baseMs());
    }

    @Test
    void ladderIsIgnoredWithoutTheEscalateDirectiveOrWithoutRungs() {
        final ResolvedSanction unengaged = sanction(Measure.MUTE, d("3h"), false, LADDER, false, null, false);
        assertFalse(STEP.compute(unengaged, Measure.MUTE, prior(2, false)).escalated());

        final ResolvedSanction empty = sanction(Measure.MUTE, d("3h"), false, NO_LADDER, true, null, false);
        final DurationCalculator.Term term = STEP.compute(empty, Measure.MUTE, prior(2, false));
        assertEquals(d("3h"), term.duration());
        assertFalse(term.escalated());
    }

    @Test
    void floorRaisesAShorterBaseOnly() {
        final ResolvedSanction shorter = sanction(Measure.MUTE, d("1h"), false, NO_LADDER, false, d("6h"), false);
        final DurationCalculator.Term raised = STEP.compute(shorter, Measure.MUTE, Precedent.NONE);
        assertEquals(d("6h"), raised.duration());
        assertEquals(HOUR, raised.baseMs());
        assertEquals(6L * HOUR, raised.finalMs());

        final ResolvedSanction longer = sanction(Measure.MUTE, d("12h"), false, NO_LADDER, false, d("6h"), false);
        assertEquals(d("12h"), STEP.compute(longer, Measure.MUTE, Precedent.NONE).duration());
    }

    @Test
    void provisionalHoldIsCutToTheCap() {
        final ResolvedSanction hold = sanction(Measure.QUARANTINE, d("3d"), true, NO_LADDER, false, null, true);
        final DurationCalculator.Term cut = STEP.compute(hold, Measure.QUARANTINE, Precedent.NONE);
        assertEquals(d("1d"), cut.duration());
        assertEquals(3L * DAY, cut.baseMs());

        final ResolvedSanction open = sanction(Measure.QUARANTINE, DurationSpec.PERMANENT, true, NO_LADDER, false, null, true);
        assertEquals(d("1d"), STEP.compute(open, Measure.QUARANTINE, Precedent.NONE).duration());

        final ResolvedSanction brief = sanction(Measure.QUARANTINE, d("2h"), true, NO_LADDER, false, null, true);
        assertEquals(d("2h"), STEP.compute(brief, Measure.QUARANTINE, Precedent.NONE).duration());
    }

    @Test
    void capAppliesToProvisionalHoldsOnlyAndZeroDisablesIt() {
        final ResolvedSanction decided = sanction(Measure.QUARANTINE, d("3d"), true, NO_LADDER, false, null, false);
        assertEquals(d("3d"), STEP.compute(decided, Measure.QUARANTINE, Precedent.NONE).duration());

        final DurationCalculator uncapped = new DurationCalculator(new EscalationConfig(true, 2.0d), 0L);
        final ResolvedSanction hold = sanction(Measure.QUARANTINE, d("3d"), true, NO_LADDER, false, null, true);
        assertEquals(d("3d"), uncapped.compute(hold, Measure.QUARANTINE, Precedent.NONE).duration());
    }

    @Test
    void nonTemporalMeasuresIgnoreTheDescription() {
        final DurationCalculator.Term permanent = STEP.compute(
                sanction(Measure.CUSTODY, DurationSpec.PERMANENT, false, LADDER, true, null, false),
                Measure.CUSTODY, prior(1, true));
        assertTrue(permanent.duration().permanent());
        assertFalse(permanent.escalated());
        assertEquals(-1, permanent.ladderIndex());
        assertEquals(0L, permanent.baseMs());
        assertEquals(-1L, permanent.finalMs());

        // A warn-first downgrade computes the term of the warning, not of the resolved measure.
        final DurationCalculator.Term instant = STEP.compute(laddered(LADDER), Measure.WARN, prior(1, false));
        assertEquals(DurationSpec.ZERO, instant.duration());
        assertFalse(instant.escalated());
        assertEquals(0L, instant.finalMs());
    }

    @Test
    void appendedTermStartsWhereThePrecedingOneEnds() {
        assertEquals(5_000L, DurationCalculator.startsAt(1_000L, 5_000L));
        // Nothing to follow, or a preceding term that ended before the issue time: the term runs from the issue time.
        assertEquals(0L, DurationCalculator.startsAt(1_000L, 0L));
        assertEquals(0L, DurationCalculator.startsAt(1_000L, 900L));
        assertEquals(5_000L + HOUR, DurationCalculator.expiresAt(d("1h"), 5_000L, Measure.MUTE));
    }

    @Test
    void expiryIsZeroForPermanentAndInstantaneousTerms() {
        assertEquals(0L, DurationCalculator.expiresAt(DurationSpec.PERMANENT, 1_000L, Measure.CUSTODY));
        assertEquals(0L, DurationCalculator.expiresAt(DurationSpec.ZERO, 1_000L, Measure.KICK));
        assertEquals(1_000L + HOUR, DurationCalculator.expiresAt(d("1h"), 1_000L, Measure.MUTE));
    }
}