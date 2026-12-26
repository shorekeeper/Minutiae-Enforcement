package org.synergyst.minutiae.resolve;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.annotation.RawAnnotation;
import org.synergyst.minutiae.layout.Layout;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.time.DurationSpec;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DepartureTest {

    private static DurationSpec d(final String raw) {
        return DurationSpec.parse(raw);
    }

    private static Layout layout(final DurationSpec duration, final DurationSpec... ladder) {
        return new Layout("griefing", false, "P.3.2", null, Measure.SUSPENSION, duration, ladder, new RawAnnotation[0]);
    }

    @Test
    void declaredDurationAndEveryRungAreWithinTheGuideline() {
        final Layout layout = layout(d("3d"), d("7d"), d("30d"), DurationSpec.PERMANENT);
        assertFalse(SanctionResolver.departs(layout, d("3d")));
        assertFalse(SanctionResolver.departs(layout, d("30d")));
        assertFalse(SanctionResolver.departs(layout, DurationSpec.PERMANENT));
        // The comparison is on the span, not on how it was written.
        assertFalse(SanctionResolver.departs(layout, d("1w")));
    }

    @Test
    void anyOtherDurationDeparts() {
        final Layout layout = layout(d("3d"), d("7d"), d("30d"));
        assertTrue(SanctionResolver.departs(layout, d("1d")));
        assertTrue(SanctionResolver.departs(layout, d("14d")));
        assertTrue(SanctionResolver.departs(layout, DurationSpec.PERMANENT));
    }

    @Test
    void layoutWithoutDurationOrLadderSetsNoGuideline() {
        assertFalse(SanctionResolver.departs(layout(null), d("1d")));
        assertTrue(SanctionResolver.departs(layout(null, d("7d")), d("1d")));
        assertTrue(SanctionResolver.departs(layout(d("7d")), d("1d")));
    }
}