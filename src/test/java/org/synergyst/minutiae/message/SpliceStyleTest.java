package org.synergyst.minutiae.message;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.log.KernelLogger;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Checks that literal text keeps the style in effect before a rich value. The bundle is read from the classpath: the data folder is empty, so the embedded layer answers every key.
 */
final class SpliceStyleTest {

    @TempDir
    Path dir;

    private MessageService service() {
        final KernelLogger log = new KernelLogger(LoggerFactory.getLogger("test"), System.nanoTime(), false);
        final MessageService service = new MessageService(log, dir.toFile(), name -> {
        }, name -> SpliceStyleTest.class.getClassLoader().getResourceAsStream(name), "en", false, 32);
        service.boot();
        return service;
    }

    /** Returns the effective colour of the first text node whose content starts with a prefix, or null when there is none or it is uncoloured. */
    private static TextColor colourOf(final Component component, final TextColor inherited, final String prefix) {
        final TextColor own = component.color() != null ? component.color() : inherited;
        if (component instanceof TextComponent text && text.content().startsWith(prefix)) {
            return own;
        }
        for (final Component child : component.children()) {
            final TextColor found = colourOf(child, own, prefix);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    @Test
    void styleFollowsTheCodesOfTheLiteral() {
        assertEquals("&8", MessageService.styleAfter("", "&#79FFB0Lifted &8("));
        assertEquals("&#8AFFEB&l", MessageService.styleAfter("&8", "x &#8AFFEB&lB"));
        assertEquals("", MessageService.styleAfter("&8&l", "a&rb"));
        assertEquals("&8", MessageService.styleAfter("&8", "no codes & here"));
        assertEquals("&8", MessageService.styleAfter("&8", "&#12"));
    }

    @Test
    void textAfterARichValueKeepsTheColourBeforeIt() {
        final Component rendered = service().render(null, MessageKey.LIFT_SUCCESS,
                Arg.n("id", 7L), Arg.s("target", "Bob"), Arg.measure("MUTE"),
                Arg.key("kind", MessageKey.LIFT_KIND_VACATE), Arg.s("actor", "Ann"));
        // The bracket that closes the kind follows a rich value; the bracket that opens it is dark grey.
        final TextColor closing = colourOf(rendered, null, ")");
        assertNotNull(closing);
        assertEquals(NamedTextColor.DARK_GRAY.value(), closing.value());
    }
}