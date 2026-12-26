package org.synergyst.minutiae.lang.eval;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.lang.LangFixture;
import org.synergyst.minutiae.lang.diag.Diagnostics;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class EvaluatorTest {

    private static long integer(final String src) {
        return ((Value.IntV) LangFixture.constant(src, "v")).value();
    }

    private static String text(final String src) {
        return ((Value.TextV) LangFixture.constant(src, "v")).value();
    }

    private static List<String> failing(final String src) {
        final Diagnostics d = new Diagnostics();
        LangFixture.evaluate(src, d);
        return LangFixture.codes(d.all());
    }

    @Test
    void stringIntrinsicsCompose() {
        assertEquals("ab3", text("const Text v = concat(lower(\"AB\"), text(3));"));
        assertEquals("x-y", text("const Text v = replace(\"x y\", \" \", \"-\");"));
        assertEquals("bc", text("const Text v = substring(\"abcd\", 1, 3);"));
        assertEquals("t", text("const Text v = trim(\"  t  \");"));
    }

    @Test
    void textRendersEveryScalar() {
        assertEquals("1d12h", text("const Text v = text(36h);"));
        assertEquals("MUTE", text("const Text v = text(Measure::MUTE);"));
        assertEquals("true", text("const Text v = text(1 < 2);"));
        assertEquals("P.2.1", text("const Text v = text(P.2.1);"));
    }

    @Test
    void substringOutOfBoundsReportsV018() {
        assertEquals(List.of("V018"), failing("const Text v = substring(\"ab\", 1, 5);"));
    }

    @Test
    void moduloAndDivisionByZero() {
        assertEquals(1L, integer("const Int v = 7 % 3;"));
        assertEquals(-1L, integer("const Int v = -7 % 3;"));
        assertEquals(List.of("V005"), failing("const Int v = 7 % 0;"));
    }

    @Test
    void roundingIntrinsics() {
        assertEquals(3L, integer("const Int v = round(2.5);"));
        assertEquals(2L, integer("const Int v = floor(2.9);"));
        assertEquals(3L, integer("const Int v = ceil(2.1);"));
        assertEquals(3L, integer("const Int v = round(to_real(6) * 0.5);"));
    }

    @Test
    void minMaxAbsOverOrderedTypes() {
        final Value.DurV d = (Value.DurV) LangFixture.constant("const Duration v = max(1h, 2h);", "v");
        assertEquals(7_200_000L, d.value().millis());
        assertEquals(3L, integer("const Int v = abs(-3);"));
        assertEquals(1L, integer("const Int v = min(1, 2);"));
    }

    @Test
    void collectionIntrinsics() {
        assertEquals(2L, integer("const Int v = length(filter({1, 2, 3}, (x) -> x > 1));"));
        assertEquals(6L, integer("const Int v = length(concat(text(1), text(23))) + 3;"));
        final Value.ListV mapped = (Value.ListV) LangFixture.constant(
                "const Int[] v = map({1, 2}, (x) -> x * 10);", "v");
        assertEquals(20L, ((Value.IntV) mapped.items().get(1)).value());
        assertTrue(((Value.BoolV) LangFixture.constant(
                "const Bool v = any({1, 2}, (x) -> x == 2);", "v")).value());
        assertFalse(((Value.BoolV) LangFixture.constant(
                "const Bool v = all({1, 2}, (x) -> x == 2);", "v")).value());
        assertTrue(((Value.BoolV) LangFixture.constant(
                "const Bool v = contains({\"a\", \"b\"}, \"b\");", "v")).value());
    }

    @Test
    void selectTakesFirstTrueBranch() {
        assertEquals(2L, integer("const Int n = 5; const Int v = select {"
                + " n > 10 => 1, n > 3 => 2, n > 0 => 3, otherwise => 0 };"));
        assertEquals(0L, integer("const Int n = -1; const Int v = select {"
                + " n > 10 => 1, otherwise => 0 };"));
    }

    @Test
    void whereBindingsEvaluateInOrder() {
        assertEquals(6L, integer("const Int v = a * b where { a = 2, b = a + 1 };"));
        assertEquals(10L, integer("const Int v = (a where { a = 4 }) + (a where { a = 6 });"));
    }

    @Test
    void guardedArmsAreTriedInOrder() {
        assertEquals(2L, integer("const Int n = 1; const Int v = match (n) {"
                + " 1 where n > 5 => 1, 1 where n > 0 => 2, _ => 0 };"));
    }

    @Test
    void integerOverflowReportsV006() {
        assertEquals(List.of("V006"), failing("const Int v = 9223372036854775807 + 1;"));
    }

    @Test
    void invalidLiteralPatternIsRejectedAtElaboration() {
        assertEquals(List.of("E043"), failing("const Bool v = \"a\" ~ \"(\";"));
    }

    @Test
    void invalidComputedPatternReportsV015() {
        assertEquals(List.of("V015"), failing("const Text p = \"(\"; const Bool v = \"a\" ~ p;"));
    }

    @Test
    void literalPatternMatchesThroughTheCompiledTable() {
        assertTrue(((Value.BoolV) LangFixture.constant(
                "const Bool v = \"abc123\" ~ \"[0-9]+\";", "v")).value());
        assertFalse(((Value.BoolV) LangFixture.constant(
                "const Bool v = \"abc\" ~ \"[0-9]+\";", "v")).value());
    }

    @Test
    void failingDeclarationDoesNotAffectSiblings() {
        final Diagnostics d = new Diagnostics();
        final Evaluator.Output out = LangFixture.evaluate(
                "const Int a = 1 / 0; const Int b = 2;", d);
        assertEquals(List.of("V005"), LangFixture.codes(d.all()));
        assertEquals(2L, ((Value.IntV) out.constants().get("b")).value());
        assertNull(out.constants().get("a"));
    }
}