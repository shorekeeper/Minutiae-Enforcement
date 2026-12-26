package org.synergyst.minutiae.lang.parse;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.lang.LangFixture;
import org.synergyst.minutiae.lang.ast.Decl;
import org.synergyst.minutiae.lang.diag.Diagnostics;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class ContextualWordTest {

    private static final String BODY =
            " { condition { trigger = Trigger::Atomic; guard = Guard::Always; } => verdict = (e) -> e; }";

    private static List<Decl> parsed(final String src) {
        final Diagnostics d = new Diagnostics();
        final List<Decl> decls = LangFixture.parse(src, d);
        assertTrue(d.all().isEmpty(), () -> LangFixture.render(d.all()));
        return decls;
    }

    private static int priorityOf(final String src) {
        return ((Decl.Automaton) parsed(src).get(0)).priority();
    }

    @Test
    void exclusiveMarksTheRule() {
        assertTrue(((Decl.Rule) parsed("rule<Chat> r exclusive" + BODY).get(0)).exclusive());
        assertFalse(((Decl.Rule) parsed("rule<Chat> r" + BODY).get(0)).exclusive());
    }

    @Test
    void priorityIsReadFromAnyItemPosition() {
        assertEquals(5, priorityOf("automaton a { priority 5; use r; }"));
        assertEquals(-3, priorityOf("automaton a { use r; priority -3; }"));
        assertEquals(0, priorityOf("automaton a { use r; }"));
    }

    @Test
    void duplicatePriorityReportsP021() {
        final Diagnostics d = new Diagnostics();
        LangFixture.parse("automaton a { priority 1; priority 2; }", d);
        assertTrue(LangFixture.codes(d.all()).contains("P021"));
    }

    @Test
    void nonIntegerPriorityReportsP021() {
        final Diagnostics d = new Diagnostics();
        LangFixture.parse("automaton a { priority high; }", d);
        assertTrue(LangFixture.codes(d.all()).contains("P021"));
    }

    @Test
    void contextualWordsRemainIdentifiers() {
        assertEquals(2, parsed("const Int exclusive = 1; const Int priority = exclusive;").size());
    }
}