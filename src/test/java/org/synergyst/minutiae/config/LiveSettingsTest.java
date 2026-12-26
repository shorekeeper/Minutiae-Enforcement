package org.synergyst.minutiae.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.engine.ArmingOverlay;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.measure.Measure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class LiveSettingsTest {

    private static final KernelLogger LOG =
            new KernelLogger(LoggerFactory.getLogger("test"), System.nanoTime(), false);

    @Test
    void absentSectionsYieldDefaults() {
        final YamlConfiguration cfg = new YamlConfiguration();
        final LiveSettings settings = new LiveSettings(LOG, () -> cfg);
        assertEquals(30, settings.safety().throttlePerMin());
        assertEquals(2, settings.appeals().maxPerSanction());
        assertEquals(86_400_000L, settings.provisionalMaxMs());
        assertEquals(600_000L, settings.repeatWindowMs());
        assertEquals(0.95d, settings.standards().required(Measure.CUSTODY));
        assertTrue(settings.broadcast().enabled());
        assertTrue(settings.escalation().probationStep());
        assertEquals(1_800_000L, settings.cosign().windowMs());
    }

    @Test
    void reloadPublishesTheSectionsAsTheyStand() {
        final YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("alam.throttle.per-minute", 5);
        cfg.set("double-jeopardy.window", "1m");
        cfg.set("provisional.max", "permanent");
        final LiveSettings settings = new LiveSettings(LOG, () -> cfg);
        assertEquals(5, settings.safety().throttlePerMin());
        assertEquals(60_000L, settings.repeatWindowMs());
        assertEquals(0L, settings.provisionalMaxMs());

        cfg.set("alam.throttle.per-minute", 9);
        cfg.set("double-jeopardy.window", "0s");
        cfg.set("provisional.max", "2h");
        cfg.set("appeals.max-per-sanction", 4);
        cfg.set("broadcast.enabled", false);
        cfg.set("escalation.probation-mode", "MULTIPLIER");
        // Nothing changes until the reload publishes the next snapshot.
        assertEquals(5, settings.safety().throttlePerMin());

        settings.reload();
        assertEquals(9, settings.safety().throttlePerMin());
        assertEquals(0L, settings.repeatWindowMs());
        assertEquals(7_200_000L, settings.provisionalMaxMs());
        assertEquals(4, settings.appeals().maxPerSanction());
        assertFalse(settings.broadcast().enabled());
        assertFalse(settings.escalation().probationStep());
    }

    @Test
    void armingOverlaySurvivesAReloadOfThePosture() {
        final YamlConfiguration cfg = new YamlConfiguration();
        final LiveSettings settings = new LiveSettings(LOG, () -> cfg);
        final ArmingOverlay overlay = settings.safety().overlay();
        overlay.set("watch", true);
        assertTrue(settings.safety().isArmed("watch"));

        cfg.set("alam.armed", true);
        settings.reload();
        assertSame(overlay, settings.safety().overlay());
        assertTrue(settings.safety().isArmed("watch"));
        assertTrue(settings.safety().isArmed("other"));

        // A runtime decision keeps its precedence over the reloaded posture in the other direction as well.
        overlay.set("other", false);
        assertFalse(settings.safety().isArmed("other"));
    }

    @Test
    void malformedSpansFallBack() {
        final YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("provisional.max", "soon");
        cfg.set("double-jeopardy.window", "permanent");
        final LiveSettings settings = new LiveSettings(LOG, () -> cfg);
        assertEquals(86_400_000L, settings.provisionalMaxMs());
        assertEquals(600_000L, settings.repeatWindowMs());
    }
}