package org.synergyst.minutiae.lang.diag;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.lang.LangFixture;
import org.synergyst.minutiae.lang.plan.Planner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

final class DiagnosticSnippetTest {

    @Test
    void snippetIsTheLineAndACaretUnderTheColumn() {
        assertEquals("bcd\n ^", Diagnostic.snippetOf("a\nbcd\nef", 2, 2));
        assertEquals("a\n^", Diagnostic.snippetOf("a\r\nbcd", 1, 1));
    }

    @Test
    void positionOutsideTheSourceHasNoSnippet() {
        assertNull(Diagnostic.snippetOf("a\nb", 5, 1));
        assertNull(Diagnostic.snippetOf("a", 0, 0));
        assertNull(Diagnostic.snippetOf(null, 1, 1));
    }

    @Test
    void longLineIsCutAroundTheColumn() {
        final String snippet = Diagnostic.snippetOf("x".repeat(200), 1, 150);
        assertEquals("x".repeat(96) + "\n" + " ".repeat(72) + "^", snippet);
    }

    @Test
    void plannerAttachesSnippetsToSyntaxErrors() {
        final Planner.Result res = LangFixture.plan("const Int x = ;");
        assertEquals("const Int x = ;\n" + " ".repeat(14) + "^", res.diagnostics().get(0).snippet());
    }
}