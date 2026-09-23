package org.synergyst.minutiae.lang.parse;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.lang.LangFixture;
import org.synergyst.minutiae.lang.ast.BinOp;
import org.synergyst.minutiae.lang.ast.Decl;
import org.synergyst.minutiae.lang.ast.Expr;
import org.synergyst.minutiae.lang.diag.Diagnostics;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class ParserTest {

    private static Expr constInit(final String src) {
        final Diagnostics d = new Diagnostics();
        final List<Decl> decls = LangFixture.parse(src, d);
        assertTrue(d.all().isEmpty(), () -> LangFixture.render(d.all()));
        return ((Decl.Const) decls.get(0)).init();
    }

    private static List<String> failing(final String src) {
        final Diagnostics d = new Diagnostics();
        LangFixture.parse(src, d);
        return LangFixture.codes(d.all());
    }

    @Test
    void selectParsesBranchesAndOtherwise() {
        final Expr e = constInit("const Int x = select { a > 1 => 1, a > 2 => 2, otherwise => 0 };");
        final Expr.Select s = assertInstanceOf(Expr.Select.class, e);
        assertEquals(2, s.branches().size());
        assertInstanceOf(Expr.IntLit.class, s.otherwise());
    }

    @Test
    void selectAcceptsTrailingCommaAfterOtherwise() {
        assertInstanceOf(Expr.Select.class,
                constInit("const Int x = select { a => 1, otherwise => 0, };"));
    }

    @Test
    void selectWithoutOtherwiseReportsP019() {
        assertTrue(failing("const Int x = select { a => 1 };").contains("P019"));
    }

    @Test
    void selectWithBranchAfterOtherwiseReportsP018() {
        assertTrue(failing("const Int x = select { otherwise => 0, a => 1 };").contains("P018"));
    }

    @Test
    void selectWithoutConditionalBranchReportsP014() {
        assertTrue(failing("const Int x = select { otherwise => 0 };").contains("P014"));
    }

    @Test
    void whereBindingsBindLooserThanOperators() {
        final Expr e = constInit("const Bool x = a && b where { a = true, b = false };");
        final Expr.Where w = assertInstanceOf(Expr.Where.class, e);
        assertInstanceOf(Expr.Binary.class, w.body());
        assertEquals(List.of("a", "b"), w.bindings().stream().map(Expr.Binding::name).toList());
    }

    @Test
    void duplicateBindingReportsP016() {
        assertTrue(failing("const Int x = a where { a = 1, a = 2 };").contains("P016"));
    }

    @Test
    void emptyBindingBlockReportsP017() {
        assertTrue(failing("const Int x = a where { };").contains("P017"));
    }

    @Test
    void matchArmAcceptsGuard() {
        final Expr e = constInit("const Int x = match (n) { 1 where n > 0 => 1, _ => 0 };");
        final Expr.Match m = assertInstanceOf(Expr.Match.class, e);
        assertNotNull(m.arms().get(0).guard());
        assertNull(m.arms().get(1).guard());
    }

    @Test
    void moduloParsesAtMultiplicativePrecedence() {
        final Expr e = constInit("const Int x = 1 + 7 % 3;");
        final Expr.Binary add = assertInstanceOf(Expr.Binary.class, e);
        assertEquals(BinOp.ADD, add.op());
        assertEquals(BinOp.MOD, ((Expr.Binary) add.right()).op());
    }

    @Test
    void importDeclarationParses() {
        final Diagnostics d = new Diagnostics();
        final List<Decl> decls = LangFixture.parse("import \"lib/common.alam\";", d);
        assertTrue(d.all().isEmpty());
        assertEquals("lib/common.alam", ((Decl.Import) decls.get(0)).path());
    }

    @Test
    void importWithoutPathReportsP020() {
        assertTrue(failing("import common;").contains("P020"));
    }

    @Test
    void rangeSpecialisationArgumentParses() {
        final Diagnostics d = new Diagnostics();
        final List<Decl> decls = LangFixture.parse(
                "template<> guard g<1d..7d, _> = (e) -> true;", d);
        assertTrue(d.all().isEmpty(), () -> LangFixture.render(d.all()));
        final Decl.TemplateSpec spec = (Decl.TemplateSpec) decls.get(0);
        assertInstanceOf(Decl.TemplateSpec.Range.class, spec.args().get(0));
        assertInstanceOf(Decl.TemplateSpec.Any.class, spec.args().get(1));
    }

    @Test
    void fusedCloseAngleAssignIsSplit() {
        final Diagnostics d = new Diagnostics();
        LangFixture.parse("template<Int N> verdict v = (e) -> e;"
                + " template<> verdict v<3>= (e) -> e;", d);
        assertTrue(d.all().isEmpty(), () -> LangFixture.render(d.all()));
    }

    @Test
    void keywordIsAdmittedAsFieldName() {
        final Expr e = constInit("const Layout l = Layout { .rule = P.1.1 };");
        final Expr.RecordLit lit = assertInstanceOf(Expr.RecordLit.class, e);
        assertEquals("rule", lit.fields().get(0).name());
    }

    @Test
    void syntaxErrorAbandonsOneDeclarationOnly() {
        final Diagnostics d = new Diagnostics();
        final List<Decl> decls = LangFixture.parse(
                "const Int a = ;\nconst Int b = 2;", d);
        assertEquals(1, decls.size());
        assertEquals("b", decls.get(0).name());
    }
}