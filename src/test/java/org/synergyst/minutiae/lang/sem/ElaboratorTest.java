package org.synergyst.minutiae.lang.sem;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.lang.LangFixture;
import org.synergyst.minutiae.lang.diag.Diagnostics;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ElaboratorTest {

    private static List<String> codes(final String src) {
        final Diagnostics d = new Diagnostics();
        LangFixture.elaborate(src, d);
        return LangFixture.codes(d.all());
    }

    private static void accepts(final String src) {
        final List<String> c = codes(src);
        assertTrue(c.isEmpty(), () -> "unexpected " + c);
    }

    @Test
    void concatIsTextOverText() {
        accepts("const Text t = concat(\"a\", \"b\");");
        assertEquals(List.of("E003"), codes("const Text t = concat(1, \"b\");"));
    }

    @Test
    void lengthIsPolymorphicOverTextAndLists() {
        accepts("const Int a = length(\"abc\");");
        accepts("const Int b = length({1, 2});");
        assertEquals(List.of("E041"), codes("const Int c = length(3);"));
    }

    @Test
    void containsIsPolymorphic() {
        accepts("const Bool a = contains(\"abc\", \"b\");");
        accepts("const Bool b = contains({1, 2}, 2);");
        assertEquals(List.of("E003"), codes("const Bool c = contains({1, 2}, \"x\");"));
    }

    @Test
    void textRendersScalarsAndSums() {
        accepts("const Text a = text(3);");
        accepts("const Text b = text(Measure::MUTE);");
        assertEquals(List.of("E041"), codes("const Text c = text({1});"));
    }

    @Test
    void numericConversionsAreExplicit() {
        accepts("const Real r = to_real(3);");
        accepts("const Int i = round(2.5);");
        assertEquals(List.of("E019"), codes("const Real r = 1 + 2.0;"));
    }

    @Test
    void minMaxRequireOrderedTypes() {
        accepts("const Duration d = min(1h, 2h);");
        assertEquals(List.of("E041"), codes("const Text t = min(\"a\", \"b\");"));
    }

    @Test
    void mapInfersResultElementType() {
        accepts("const Int[] xs = map({1, 2}, (x) -> x * 2);");
        accepts("const Text[] ys = map({1, 2}, (x) -> text(x));");
        assertEquals(List.of("E003"), codes("const Text[] zs = map({1, 2}, (x) -> x * 2);"));
    }

    @Test
    void filterAndAnyTakePredicates() {
        accepts("const Int[] xs = filter({1, 2, 3}, (x) -> x > 1);");
        accepts("const Bool b = any({1, 2}, (x) -> x == 2);");
        assertEquals(List.of("E003"), codes("const Bool b = all({1, 2}, (x) -> x);"));
    }

    @Test
    void intrinsicIsNotAValue() {
        assertEquals(List.of("E036"), codes("const Int n = length;"));
    }

    @Test
    void userDeclarationShadowsIntrinsic() {
        accepts("const Int length = 3; const Int n = length;");
    }

    @Test
    void moduloIsIntegerOnly() {
        accepts("const Int n = 7 % 3;");
        assertEquals(List.of("E003"), codes("const Real n = 7.0 % 3.0;"));
    }

    @Test
    void selectUnifiesBranchTypes() {
        accepts("const Int n = select { true => 1, otherwise => 2 };");
        assertEquals(List.of("E003"), codes("const Int n = select { true => 1, otherwise => \"x\" };"));
        assertEquals(List.of("E003"), codes("const Int n = select { 1 => 1, otherwise => 2 };"));
    }

    @Test
    void whereBindingsAreSequentialAndScoped() {
        accepts("const Int n = a + b where { a = 1, b = a + 1 };");
        assertEquals(List.of("E001"), codes("const Int n = a where { a = b, b = 1 };"));
        assertEquals(List.of("E001"), codes("const Int n = a; const Int m = a where { a = 1 };"));
    }

    @Test
    void whereBindingMayShadowOuterName() {
        accepts("const Int a = 1; const Int n = a where { a = 2 };");
    }

    @Test
    void guardedArmDoesNotCoverExhaustiveness() {
        assertEquals(List.of("E011"),
                codes("const Int n = 1; const Int m = match (n) { _ where n > 0 => 1 };"));
        accepts("const Int n = 1; const Int m = match (n) { _ where n > 0 => 1, _ => 0 };");
    }

    @Test
    void guardedArmAfterCoveredPatternIsUnreachable() {
        assertEquals(List.of("E012"),
                codes("const Int n = 1; const Int m = match (n) { 1 => 1, 1 where n > 0 => 2, _ => 0 };"));
    }

    @Test
    void armGuardMustBeBoolean() {
        assertEquals(List.of("E003"),
                codes("const Int n = 1; const Int m = match (n) { 1 where n => 1, _ => 0 };"));
    }

    @Test
    void listTemplateParameterIsAdmissible() {
        accepts("template<Text[] TS> guard g = (e) -> contains(TS, e.subject_name);");
    }

    @Test
    void nestedListTemplateParameterIsRejected() {
        assertEquals(List.of("E028"), codes("template<Text[][] TS> guard g = (e) -> true;"));
    }

    @Test
    void rangeSpecialisationRequiresOrderedType() {
        accepts("template<Duration D> guard g = (e) -> false;"
                + " template<> guard g<1d..7d> = (e) -> true;");
        assertEquals(List.of("E042"), codes("template<Text T> guard g = (e) -> false;"
                + " template<> guard g<\"a\"..\"b\"> = (e) -> true;"));
    }

    @Test
    void unresolvedImportReportsE039() {
        assertEquals(List.of("E039"), codes("import \"lib/x.alam\";"));
    }

    @Test
    void queryBuiltinIsRejectedInPurePosition() {
        assertEquals(List.of("E007"), codes(
                "const Int n = 1; const Int m = m where { m = now() };"));
    }
}