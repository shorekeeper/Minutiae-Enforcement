package org.synergyst.minutiae.engine;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

final class SafetyConfigTest {

    @Test
    void immunityCoversEveryListedRankUnlessConfigured() {
        assertEquals("", SafetyConfig.from(null).immuneFrom());

        final YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("armed", true);
        assertEquals("", SafetyConfig.from(cfg).immuneFrom());

        cfg.set("immune-from", " moderator ");
        assertEquals("moderator", SafetyConfig.from(cfg).immuneFrom());
    }

    @Test
    void noneSwitchesTheImmunityOff() {
        final YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("immune-from", "None");
        assertNull(SafetyConfig.from(cfg).immuneFrom());
    }
}