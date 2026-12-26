package org.synergyst.minutiae.execute;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.time.DurationSpec;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CosignConfigTest {

    private static final KernelLogger LOG =
            new KernelLogger(LoggerFactory.getLogger("test"), System.nanoTime(), false);

    private static DurationSpec d(final String raw) {
        return DurationSpec.parse(raw);
    }

    @Test
    void absentSectionDemandsTheSignatureForThePermanentMeasure() {
        final CosignConfig config = CosignConfig.from(null, LOG);
        assertTrue(config.requires(Measure.CUSTODY, DurationSpec.PERMANENT));
        assertFalse(config.requires(Measure.SUSPENSION, d("90d")));
        assertEquals(1_800_000L, config.windowMs());
    }

    @Test
    void listedTemporalMeasureIsBoundByTheTermThreshold() {
        final YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("required-for", List.of("CUSTODY", "SUSPENSION", "KICK", "BOGUS"));
        cfg.set("term-from", "7d");
        cfg.set("window", "10m");
        final CosignConfig config = CosignConfig.from(cfg, LOG);

        // The instantaneous and the unknown entry are skipped.
        assertEquals(Set.of(Measure.CUSTODY, Measure.SUSPENSION), config.requiredFor());
        assertEquals(600_000L, config.windowMs());
        assertFalse(config.requires(Measure.SUSPENSION, d("6d")));
        assertTrue(config.requires(Measure.SUSPENSION, d("7d")));
        assertTrue(config.requires(Measure.SUSPENSION, DurationSpec.PERMANENT));
        assertFalse(config.requires(Measure.MUTE, d("30d")));
    }

    @Test
    void emptyListDisablesTheRequirementAndBadSpansFallBack() {
        final YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("required-for", List.of());
        cfg.set("term-from", "permanent");
        cfg.set("window", "soon");
        final CosignConfig config = CosignConfig.from(cfg, LOG);
        assertFalse(config.requires(Measure.CUSTODY, DurationSpec.PERMANENT));
        assertEquals(30L * 86_400_000L, config.termFromMs());
        assertEquals(1_800_000L, config.windowMs());
    }
}