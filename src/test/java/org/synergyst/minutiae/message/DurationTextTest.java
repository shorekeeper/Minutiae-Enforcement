package org.synergyst.minutiae.message;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.time.DurationSpec;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Renders durations through the shipped bundles, which are read from the classpath: the data folder is empty, so the embedded layer answers every key.
 */
final class DurationTextTest {

    @TempDir
    Path dir;

    private MessageService service(final String locale) {
        final KernelLogger log = new KernelLogger(LoggerFactory.getLogger("test"), System.nanoTime(), false);
        final MessageService service = new MessageService(log, dir.toFile(), name -> {
        }, name -> DurationTextTest.class.getClassLoader().getResourceAsStream(name), locale, false, 32);
        service.boot();
        return service;
    }

    private static DurationSpec d(final String raw) {
        return DurationSpec.parse(raw);
    }

    @Test
    void russianUnitsAreSpacedAndAbbreviated() {
        final MessageService ru = service("ru");
        assertEquals("1 дн. 12 ч", ru.durationText(null, d("36h")));
        assertEquals("1 ч 30 мин", ru.durationText(null, d("90m")));
        assertEquals("45 с", ru.durationText(null, d("45s")));
    }

    @Test
    void weeksAreUsedOnlyForWholeWeeks() {
        final MessageService ru = service("ru");
        assertEquals("1 нед.", ru.durationText(null, d("7d")));
        assertEquals("30 дн.", ru.durationText(null, d("30d")));
        assertEquals("8 дн.", ru.durationText(null, d("8d")));
    }

    @Test
    void edgeSpansRenderThroughTheirFragments() {
        final MessageService ru = service("ru");
        assertEquals("навсегда", ru.durationText(null, DurationSpec.PERMANENT));
        assertEquals("без срока", ru.durationText(null, DurationSpec.ZERO));
        assertEquals("без срока", ru.durationText(null, null));
        assertEquals("1 с", ru.durationText(null, new DurationSpec(400L, false)));
    }

    @Test
    void bareSuffixTemplatesFollowTheCount() {
        final MessageService en = service("en");
        assertEquals("1d 12h", en.durationText(null, d("36h")));
        assertEquals("30d", en.durationText(null, d("30d")));
    }
}