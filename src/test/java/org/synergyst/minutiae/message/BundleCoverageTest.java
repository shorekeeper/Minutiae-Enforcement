package org.synergyst.minutiae.message;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks the shipped bundles against the key set, so a key added without its template, or a template misplaced in the YAML tree, fails the build instead of rendering as a placeholder.
 */
final class BundleCoverageTest {

    private static MessageBundle shipped(final String tag) throws IOException {
        try (final InputStream in = BundleCoverageTest.class.getClassLoader().getResourceAsStream("lang/" + tag + ".yml")) {
            assertNotNull(in, "bundle " + tag + " is not on the classpath");
            return MessageBundle.load(tag, YamlConfiguration.loadConfiguration(
                    new InputStreamReader(in, StandardCharsets.UTF_8)));
        }
    }

    private static List<String> missing(final String tag) throws IOException {
        final MessageBundle bundle = shipped(tag);
        final List<String> out = new ArrayList<>();
        for (final MessageKey key : MessageKey.values()) {
            if (bundle.template(key) == null) {
                out.add(key.path());
            }
        }
        return out;
    }

    @Test
    void englishBundleDefinesEveryKey() throws IOException {
        assertEquals(List.of(), missing("en"));
    }

    @Test
    void russianBundleDefinesEveryKey() throws IOException {
        assertEquals(List.of(), missing("ru"));
    }

    @Test
    void clientPlaceholdersSurviveRendering() throws IOException {
        // The client substitutes these itself; a bundle that drops one would leave the summary or an action without its number.
        for (final String tag : new String[]{"en", "ru"}) {
            final MessageBundle bundle = shipped(tag);
            assertTrue(bundle.template(MessageKey.PANEL_SUMMARY).contains("{values}"), tag);
            assertTrue(bundle.template(MessageKey.PANEL_SUMMARY).contains("{subkeys}"), tag);
            assertTrue(bundle.template(MessageKey.PANEL_ACTION_LIFT).contains("{id}"), tag);
            assertTrue(bundle.template(MessageKey.PANEL_ACTION_ACCEPT).contains("{id}"), tag);
            assertTrue(bundle.template(MessageKey.PANEL_ACTION_DENY).contains("{id}"), tag);
        }
    }
}