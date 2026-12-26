package org.synergyst.minutiae.lang.plan;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.lang.LangFixture;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ExampleUnitTest {

    @Test
    void shippedReferenceUnitPlans() throws IOException {
        final String source;
        try (final InputStream in = ExampleUnitTest.class.getResourceAsStream("/alam/example.alam")) {
            assertNotNull(in, "the reference unit is not on the classpath");
            source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        final Planner.Result res = Planner.plan("example.alam", source, LangFixture.RULES);
        assertTrue(res.ok(), () -> LangFixture.render(res.diagnostics()));
        assertEquals(1, res.plan().ruleCount());
        assertTrue(res.plan().automata().get("chat_watch").get(0).exclusive());
        assertEquals(10, res.plan().priorities().get("chat_watch").intValue());
    }
}