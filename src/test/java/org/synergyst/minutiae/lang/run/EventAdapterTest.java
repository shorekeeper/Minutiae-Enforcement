package org.synergyst.minutiae.lang.run;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.engine.EventFacts;
import org.synergyst.minutiae.engine.EventKind;
import org.synergyst.minutiae.lang.eval.Value;
import org.synergyst.minutiae.lang.types.Builtins;
import org.synergyst.minutiae.lang.types.Type;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class EventAdapterTest {

    private static Type.Rec shape(final String event) {
        final Type.Event ev = Builtins.event(event);
        return new Type.Rec(ev.name(), ev.fields());
    }

    @Test
    void subjectAndNameAreText() {
        final UUID id = UUID.randomUUID();
        final Value.RecordV r = EventAdapter.toRecord(
                new EventFacts(EventKind.CHAT, id, "Bob", Map.of("message", "m", "length", 1L)),
                shape("Chat"));
        assertEquals(id.toString(), ((Value.TextV) r.field("subject")).value());
        assertEquals("Bob", ((Value.TextV) r.field("subject_name")).value());
        assertEquals(1L, ((Value.IntV) r.field("length")).value());
    }

    @Test
    void absentFieldsDegradeToNeutralValues() {
        final Value.RecordV r = EventAdapter.toRecord(
                new EventFacts(EventKind.CHAT, null, null, Map.of()), shape("Chat"));
        assertEquals("", ((Value.TextV) r.field("subject")).value());
        assertEquals("", ((Value.TextV) r.field("message")).value());
        assertEquals(0L, ((Value.IntV) r.field("length")).value());
    }

    @Test
    void realFieldsConvertFromNumbers() {
        final Value.RecordV r = EventAdapter.toRecord(
                new EventFacts(EventKind.EVASION, null, "x", Map.of("score", 0.5d, "banned", "u")),
                shape("Evasion"));
        assertEquals(0.5d, ((Value.RealV) r.field("score")).value());
        assertEquals("u", ((Value.TextV) r.field("banned")).value());
    }
}