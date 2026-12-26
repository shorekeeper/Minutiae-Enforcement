package org.synergyst.minutiae.lang.parse;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.lang.LangFixture;
import org.synergyst.minutiae.lang.ast.Decl;
import org.synergyst.minutiae.lang.ast.Expr;
import org.synergyst.minutiae.lang.diag.Diagnostics;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Holds the parser to one diagnostic per fault on the two paths where a failed construct could leak into what follows it: a lambda whose body fails, and a split {@code >=} whose declaration is abandoned.
 */
final class ParserRecoveryTest {

    private static List<String> codes(final String src) {
        final Diagnostics d = new Diagnostics();
        LangFixture.parse(src, d);
        return LangFixture.codes(d.all());
    }

    private static Expr init(final String src) {
        final Diagnostics d = new Diagnostics();
        final List<Decl> decls = LangFixture.parse(src, d);
        assertTrue(d.all().isEmpty(), () -> LangFixture.render(d.all()));
        return ((Decl.Const) decls.get(0)).init();
    }

    @Test
    void faultInLambdaBodyIsReportedOnce() {
        assertEquals(List.of("P003"), codes("const Int x = (e) -> ;"));
    }

    @Test
    void faultInLambdaBodyAfterAngleIsReportedOnce() {
        // The '<' is first tried as an instantiation argument list; the body fault inside that attempt stays silent and the relational reparse reports it once.
        assertEquals(List.of("P003"), codes("const Bool x = a < (e) -> ;"));
    }

    @Test
    void lambdaAndGroupFormsParse() {
        assertEquals(List.of("a", "b"), assertInstanceOf(Expr.Lambda.class, init("const Int x = (a, b) -> a;")).params());
        assertEquals(List.of(), assertInstanceOf(Expr.Lambda.class, init("const Int x = () -> 1;")).params());
        assertInstanceOf(Expr.NameRef.class, init("const Int x = (a);"));
        assertInstanceOf(Expr.Binary.class, init("const Int x = (a + 1) * 2;"));
    }

    @Test
    void malformedLambdaHeadIsAGroupFault() {
        assertEquals(List.of("P001"), codes("const Int x = (a, b + 1);"));
    }

    @Test
    void pendingAssignDoesNotOutliveItsDeclaration() {
        final Diagnostics d = new Diagnostics();
        final List<Decl> decls = LangFixture.parse("matrix<Row>= ; const Int x 5;", d);
        assertEquals(List.of("P001", "P001"), LangFixture.codes(d.all()));
        assertTrue(decls.isEmpty());
    }
}