package org.synergyst.minutiae.web;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class JsonTest {

    @Test
    void flatObjectParses() {
        final Map<String, String> m = Json.parseFlat(" {\"type\":\"lift\", \"id\": 42, \"ok\": true, \"x\": -1.5e3} ");
        assertEquals("lift", m.get("type"));
        assertEquals("42", m.get("id"));
        assertEquals("true", m.get("ok"));
        assertEquals("-1.5e3", m.get("x"));
        assertTrue(Json.parseFlat("{}").isEmpty());
    }

    @Test
    void nullMemberIsAbsent() {
        final Map<String, String> m = Json.parseFlat("{\"reason\": null, \"id\": 1}");
        assertFalse(m.containsKey("reason"));
        assertEquals("1", m.get("id"));
    }

    @Test
    void escapesAreDecoded() {
        assertEquals("a\"b\\c\n\u00e9/", Json.parseFlat("{\"k\":\"a\\\"b\\\\c\\n\\u00e9\\/\"}").get("k"));
    }

    @Test
    void anythingButOneFlatObjectIsRejected() {
        for (final String bad : new String[]{
                "", "[]", "{\"a\":{}}", "{\"a\":[1]}", "{\"a\":1,}", "{\"a\":1} x", "{\"a\":nul}",
                "{\"a\":1,\"a\":2}", "{\"a\":\"open}", "{a:1}", "{\"a\":01}", "{\"a\":\"\\x\"}"}) {
            assertThrows(IllegalArgumentException.class, () -> Json.parseFlat(bad), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> Json.parseFlat(null));
    }
}