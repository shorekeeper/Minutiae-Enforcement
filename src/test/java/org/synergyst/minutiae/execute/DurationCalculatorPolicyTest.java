package org.synergyst.minutiae.execute;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.resolve.ResolvedSanction;
import org.synergyst.minutiae.storage.Precedent;
import org.synergyst.minutiae.time.DurationSpec;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Checks that the calculator reads its policy at each computation, which is what lets a configuration reload reach it.
 */
final class DurationCalculatorPolicyTest {

    private static final long HOUR = 3_600_000L;

    private static DurationSpec d(final String raw) {
        return DurationSpec.parse(raw);
    }

    private static ResolvedSanction sanction(final Measure measure, final DurationSpec duration, final boolean overridden,
                                             final List<DurationSpec> ladder, final boolean escalate,
                                             final boolean provisional) {
        return new ResolvedSanction("Bob", null, measure, "P.2.1", List.of(), null, duration, overridden, ladder,
                0L, Map.of(), 0, 0L, 0L, ResolvedSanction.Windows.NONE, ResolvedSanction.Attribution.NONE,
                new ResolvedSanction.Flags(false, provisional, true, false, escalate, false));
    }

    @Test
    void capIsReadAtEachComputation() {
        final AtomicLong cap = new AtomicLong(HOUR);
        final DurationCalculator calculator = new DurationCalculator(() -> new EscalationConfig(true, 2.0d), cap::get);
        final ResolvedSanction hold = sanction(Measure.QUARANTINE, d("3d"), true, List.of(), false, true);

        assertEquals(HOUR, calculator.compute(hold, Measure.QUARANTINE, Precedent.NONE).finalMs());
        cap.set(0L);
        assertEquals(72L * HOUR, calculator.compute(hold, Measure.QUARANTINE, Precedent.NONE).finalMs());
    }

    @Test
    void probationModeIsReadAtEachComputation() {
        final AtomicReference<EscalationConfig> policy = new AtomicReference<>(new EscalationConfig(true, 2.0d));
        final DurationCalculator calculator = new DurationCalculator(policy::get, () -> 0L);
        final ResolvedSanction laddered = sanction(Measure.MUTE, d("1h"), false, List.of(d("1h"), d("1d")), true, false);
        final Precedent probation = new Precedent(0, 0, true);

        assertEquals(d("1d"), calculator.compute(laddered, Measure.MUTE, probation).duration());
        policy.set(new EscalationConfig(false, 2.0d));
        assertEquals(d("2h"), calculator.compute(laddered, Measure.MUTE, probation).duration());
    }
}