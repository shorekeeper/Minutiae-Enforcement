package org.synergyst.minutiae.engine;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.measure.Measure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ProofStandardsTest {

    private static final KernelLogger LOG =
            new KernelLogger(LoggerFactory.getLogger("test"), System.nanoTime(), false);

    @Test
    void defaultsRiseWithSeverityAndFillUnlistedMeasures() {
        final ProofStandards s = ProofStandards.from(null, LOG);
        assertEquals(0.5d, s.required(Measure.WARN));
        assertEquals(0.5d, s.required(Measure.CENSURE));
        assertEquals(0.6d, s.required(Measure.MUTE));
        assertEquals(0.6d, s.required(Measure.KICK));
        assertEquals(0.6d, s.required(Measure.QUARANTINE));
        assertEquals(0.8d, s.required(Measure.SUSPENSION));
        assertEquals(0.95d, s.required(Measure.CUSTODY));
    }

    @Test
    void invalidEntriesAreSkipped() {
        final YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("MUTE", 0.7d);
        cfg.set("bogus", 0.5d);
        cfg.set("CUSTODY", 1.5d);
        final ProofStandards s = ProofStandards.from(cfg, LOG);
        assertEquals(0.0d, s.required(Measure.WARN));
        assertEquals(0.7d, s.required(Measure.MUTE));
        assertEquals(0.7d, s.required(Measure.CUSTODY));
    }

    @Test
    void evidenceIsDemandedFromTheThresholdUp() {
        final YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("MUTE", 0.6d);
        cfg.set("SUSPENSION", 0.8d);
        cfg.set("evidence-from", 0.8d);
        final ProofStandards s = ProofStandards.from(cfg, LOG);
        assertFalse(s.demandsEvidence(Measure.WARN));
        assertFalse(s.demandsEvidence(Measure.MUTE));
        assertTrue(s.demandsEvidence(Measure.SUSPENSION));
        // An unlisted heavier measure carries the standard of the one before it, and the demand with it.
        assertTrue(s.demandsEvidence(Measure.CUSTODY));
        // The threshold key is not a measure and changes no standard.
        assertEquals(0.8d, s.required(Measure.CUSTODY));
    }

    @Test
    void absentOrInvalidThresholdDemandsNothing() {
        assertFalse(ProofStandards.from(null, LOG).demandsEvidence(Measure.CUSTODY));

        final YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("CUSTODY", 0.95d);
        assertFalse(ProofStandards.from(cfg, LOG).demandsEvidence(Measure.CUSTODY));

        cfg.set("evidence-from", 1.5d);
        assertFalse(ProofStandards.from(cfg, LOG).demandsEvidence(Measure.CUSTODY));
    }
}