package org.synergyst.minutiae.lang.lex;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.lang.LangFixture;
import org.synergyst.minutiae.lang.diag.Diagnostics;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.synergyst.minutiae.lang.lex.TokenKind.*;

final class LexerTest {

    private static List<TokenKind> kinds(final String src, final Diagnostics diags) {
        final TokenBuffer buf = Lexer.lex(src, diags);
        final List<TokenKind> out = new ArrayList<>(buf.size());
        for (int i = 0; i < buf.size(); i++) {
            out.add(buf.kind(i));
        }
        return out;
    }

    private static List<TokenKind> kinds(final String src) {
        final Diagnostics d = new Diagnostics();
        final List<TokenKind> k = kinds(src, d);
        assertTrue(d.all().isEmpty(), () -> LangFixture.render(d.all()));
        return k;
    }

    @Test
    void newKeywordsAreClassified() {
        assertEquals(List.of(KW_SELECT, KW_OTHERWISE, KW_IMPORT, EOF),
                kinds("select otherwise import"));
    }

    @Test
    void identifierPrefixedByKeywordIsIdentifier() {
        assertEquals(List.of(IDENT, IDENT, EOF), kinds("selected imports"));
    }

    @Test
    void percentIsAnOperator() {
        assertEquals(List.of(INT, PERCENT, INT, EOF), kinds("7 % 3"));
    }

    @Test
    void durationRangeLexesAsThreeTokens() {
        assertEquals(List.of(DURATION, DOTDOT, DURATION, EOF), kinds("1d..7d"));
    }

    @Test
    void integerRangeLexesAsThreeTokens() {
        assertEquals(List.of(INT, DOTDOT, INT, EOF), kinds("1..3"));
    }

    @Test
    void realRequiresDigitAfterDot() {
        assertEquals(List.of(REAL, EOF), kinds("0.95"));
        assertEquals(List.of(INT, DOT, IDENT, EOF), kinds("1.x"));
    }

    @Test
    void ruleIdentifierIsGreedy() {
        final TokenBuffer buf = Lexer.lex("P.2.1 P", new Diagnostics());
        assertEquals(RULE_ID, buf.kind(0));
        assertEquals("P.2.1", buf.lexeme(0));
        assertEquals(IDENT, buf.kind(1));
    }

    @Test
    void compoundDurationIsOneToken() {
        final TokenBuffer buf = Lexer.lex("1d12h30m", new Diagnostics());
        assertEquals(DURATION, buf.kind(0));
        assertEquals("1d12h30m", buf.lexeme(0));
    }

    @Test
    void malformedDurationReportsL004() {
        final Diagnostics d = new Diagnostics();
        final List<TokenKind> k = kinds("3hx", d);
        assertEquals(List.of("L004"), LangFixture.codes(d.all()));
        assertEquals(ERROR, k.get(0));
    }

    @Test
    void unterminatedTextReportsL002() {
        final Diagnostics d = new Diagnostics();
        kinds("\"open", d);
        assertEquals(List.of("L002"), LangFixture.codes(d.all()));
    }

    @Test
    void strayAmpersandReportsL007() {
        final Diagnostics d = new Diagnostics();
        kinds("a & b", d);
        assertEquals(List.of("L007"), LangFixture.codes(d.all()));
    }

    @Test
    void textEscapesAreDecoded() {
        final TokenBuffer buf = Lexer.lex("\"a\\\"b\\n\"", new Diagnostics());
        assertEquals("a\"b\n", buf.textValue(0));
    }

    @Test
    void commentsAreTrivia() {
        assertEquals(List.of(INT, INT, EOF), kinds("1 // c\n /* block */ 2"));
    }
}