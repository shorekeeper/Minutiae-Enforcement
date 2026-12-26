package org.synergyst.minutiae.lang.parse;

import org.synergyst.minutiae.lang.ast.*;
import org.synergyst.minutiae.lang.diag.DiagnosticSink;
import org.synergyst.minutiae.lang.lex.TokenBuffer;
import org.synergyst.minutiae.lang.lex.TokenKind;
import org.synergyst.minutiae.time.DurationSpec;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.synergyst.minutiae.lang.lex.TokenKind.*;

/**
 * Recursive-descent parser of the definition language.
 *
 * <p>The parser consumes a terminated token buffer and yields the declaration list of one compilation unit. Well-formed declarations are retained regardless of sibling failures: on a syntax violation the enclosing declaration is abandoned, a positioned diagnostic is reported, and the cursor is resynchronised to the next declaration keyword.
 *
 * <p>Two constructions require lookahead beyond one token and are resolved by bounded speculation: instantiation argument lists after a name or path, and lambda parameter lists after an opening parenthesis. A speculation frame saves the cursor, suppresses diagnostics, and restores the cursor on failure; the non-speculative reparse of the same span produces any genuine diagnostics. Control flow inside the parser uses a preallocated stackless sentinel; no throwable escapes {@link #parse}.
 *
 * <p>The keyword {@code where} serves three positions, each syntactically unambiguous: after a template parameter list it opens the constraint block; after a match pattern it introduces an arm guard; after a complete expression and immediately before {@code {} it opens a binding block, which binds looser than every operator so that {@code a && b where { ... }} scopes the bindings over the whole conjunction.
 *
 * <p>Where a type-argument or specialisation-argument list is immediately followed by an equals sign, the lexer's maximal munch yields a fused {@code >=} token. The parser splits that token, treating it as a closing angle followed by a pending assignment.
 *
 * <p>The instance holds mutable cursor state and is single-use.
 */
public final class Parser {

    /** Stackless control-flow sentinel; carries no message and no trace. */
    private static final class Abort extends RuntimeException {
        static final Abort INSTANCE = new Abort();

        private Abort() {
            super(null, null, false, false);
        }
    }

    private final TokenBuffer buf;
    private final DiagnosticSink diags;
    private int cur;
    private int speculationDepth;
    private boolean pendingAssignFromGe;

    private Parser(final TokenBuffer buffer, final DiagnosticSink diagnostics) {
        this.buf = buffer;
        this.diags = diagnostics;
    }

    /**
     * Parses one compilation unit.
     *
     * @param buffer      the terminated token buffer
     * @param diagnostics the sink receiving syntax diagnostics
     * @return successfully parsed declarations, in source order
     */
    public static List<Decl> parse(final TokenBuffer buffer, final DiagnosticSink diagnostics) {
        return new Parser(buffer, diagnostics).unit();
    }

    // ------------------------------------------------------------------
    // Compilation unit
    // ------------------------------------------------------------------

    private List<Decl> unit() {
        final List<Decl> out = new ArrayList<>();
        while (!at(EOF)) {
            try {
                out.add(declaration());
            } catch (final Abort a) {
                syncTopLevel();
            }
        }
        return out;
    }

    private Decl declaration() {
        // A pending half of a split '>=' belongs to the declaration that split it; one left behind by an abandoned declaration must not stand in for the '=' of the next.
        pendingAssignFromGe = false;
        return switch (kind()) {
            case KW_IMPORT -> importDecl();
            case KW_CONST -> constDecl();
            case KW_SCHEMA -> schemaDecl();
            case KW_MATRIX -> matrixDecl();
            case KW_TRANSFORM -> transformDecl();
            case KW_EXPAND -> expandDecl();
            case KW_TEMPLATE -> templateDecl();
            case KW_RULE -> ruleDecl();
            case KW_AUTOMATON -> automatonDecl();
            default -> {
                report("P002", "expected a declaration but found " + describe());
                throw Abort.INSTANCE;
            }
        };
    }

    // ------------------------------------------------------------------
    // Declarations
    // ------------------------------------------------------------------

    private Decl importDecl() {
        final Pos pos = pos();
        expect(KW_IMPORT, "expected 'import'");
        if (!at(TEXT)) {
            report("P020", "expected a quoted import path but found " + describe());
            throw Abort.INSTANCE;
        }
        final String path = buf.textValue(cur);
        advance();
        expect(SEMI, "expected ';' after import path");
        return new Decl.Import(path, pos);
    }

    private Decl constDecl() {
        final Pos pos = pos();
        expect(KW_CONST, "expected 'const'");
        final TypeRef type = type();
        final String name = ident("constant name");
        expectAssign();
        final Expr init = expr();
        expect(SEMI, "expected ';' after constant initializer");
        return new Decl.Const(type, name, init, pos);
    }

    private Decl schemaDecl() {
        final Pos pos = pos();
        expect(KW_SCHEMA, "expected 'schema'");
        final String name = ident("schema name");
        expect(LBRACE, "expected '{' after schema name");
        final List<Decl.Schema.Field> fields = new ArrayList<>(4);
        while (!at(RBRACE) && !at(EOF)) {
            final Pos fp = pos();
            final TypeRef ft = type();
            final String fn = nameLike("field name");
            expect(SEMI, "expected ';' after schema field");
            fields.add(new Decl.Schema.Field(ft, fn, fp));
        }
        expect(RBRACE, "expected '}' to close schema '" + name + "'");
        return new Decl.Schema(name, fields, pos);
    }

    private Decl matrixDecl() {
        final Pos pos = pos();
        expect(KW_MATRIX, "expected 'matrix'");
        expect(LT, "expected '<' after 'matrix'");
        final TypeRef schema = type();
        expectCloseAngle();
        final String name = ident("matrix name");
        expect(LBRACE, "expected '{' after matrix name");
        final List<Decl.Matrix.Row> rows = new ArrayList<>(8);
        while (!at(RBRACE) && !at(EOF)) {
            final Pos rp = pos();
            expect(KW_ROW, "expected 'row'");
            expect(LPAREN, "expected '(' after 'row'");
            final List<Expr> cells = new ArrayList<>(4);
            if (!at(RPAREN)) {
                cells.add(expr());
                while (eat(COMMA)) {
                    cells.add(expr());
                }
            }
            expect(RPAREN, "expected ')' to close row");
            expect(SEMI, "expected ';' after row");
            rows.add(new Decl.Matrix.Row(cells, rp));
        }
        expect(RBRACE, "expected '}' to close matrix '" + name + "'");
        return new Decl.Matrix(schema, name, rows, pos);
    }

    private Decl transformDecl() {
        final Pos pos = pos();
        expect(KW_TRANSFORM, "expected 'transform'");
        expect(LT, "expected '<' after 'transform'");
        final TypeRef from = type();
        expect(ARROW, "expected '->' between transform source and target types");
        final TypeRef to = type();
        expectCloseAngle();
        final String name = ident("transform name");
        expectAssign();
        final Expr body = expr();
        expect(SEMI, "expected ';' after transform body");
        return new Decl.Transform(from, to, name, body, pos);
    }

    private Decl expandDecl() {
        final Pos pos = pos();
        expect(KW_EXPAND, "expected 'expand'");
        final Expr application = expr();
        if (!(application instanceof Expr.Call)) {
            report("P007", "'expand' requires a transform application of the form name(argument)");
        }
        expect(SEMI, "expected ';' after expansion");
        return new Decl.Expand(application, pos);
    }

    private Decl templateDecl() {
        final Pos pos = pos();
        expect(KW_TEMPLATE, "expected 'template'");
        expect(LT, "expected '<' after 'template'");

        if (eat(GT)) {
            return templateSpec(pos);
        }
        final List<Decl.Template.Param> params = new ArrayList<>(2);
        do {
            final Pos pp = pos();
            final TypeRef pt = type();
            if (!at(IDENT)) {
                report("P011", "expected a template parameter name");
                throw Abort.INSTANCE;
            }
            params.add(new Decl.Template.Param(pt, ident("parameter name"), pp));
        } while (eat(COMMA));
        expectCloseAngle();

        final List<Expr> constraints = new ArrayList<>(2);
        if (eat(KW_WHERE)) {
            expect(LBRACE, "expected '{' after 'where'");
            if (at(RBRACE)) {
                report("P009", "constraint block must contain at least one constraint");
            }
            while (!at(RBRACE) && !at(EOF)) {
                constraints.add(expr());
                expect(SEMI, "expected ';' after constraint");
            }
            expect(RBRACE, "expected '}' to close constraint block");
        }
        final Decl.TemplateKind tk = templateKind();
        final String name = ident("template name");
        expectAssign();
        final Expr body = expr();
        expect(SEMI, "expected ';' after template body");
        return new Decl.Template(params, constraints, tk, name, body, pos);
    }

    private Decl templateSpec(final Pos pos) {
        final Decl.TemplateKind tk = templateKind();
        final String name = ident("specialised template name");
        expect(LT, "expected '<' to open specialisation arguments");
        final List<Decl.TemplateSpec.SpecArg> args = new ArrayList<>(2);
        do {
            if (at(WILDCARD)) {
                args.add(new Decl.TemplateSpec.Any(pos()));
                advance();
                continue;
            }
            // Specialisation arguments share the instantiation-argument grammar: additive only, so the closing '>' survives. A '..' between two arguments forms an inclusive range.
            final Expr lo = addExpr();
            if (eat(DOTDOT)) {
                final Expr hi = addExpr();
                args.add(new Decl.TemplateSpec.Range(lo, hi, lo.pos()));
            } else {
                args.add(new Decl.TemplateSpec.Given(lo));
            }
        } while (eat(COMMA));
        expectCloseAngle();
        expectAssign();
        final Expr body = expr();
        expect(SEMI, "expected ';' after specialisation body");
        return new Decl.TemplateSpec(tk, name, args, body, pos);
    }

    private Decl.TemplateKind templateKind() {
        if (eat(KW_VERDICT)) {
            return Decl.TemplateKind.VERDICT;
        }
        if (eat(KW_GUARD)) {
            return Decl.TemplateKind.GUARD;
        }
        report("P001", "expected 'verdict' or 'guard' but found " + describe());
        throw Abort.INSTANCE;
    }

    private Decl ruleDecl() {
        final Pos pos = pos();
        expect(KW_RULE, "expected 'rule'");
        expect(LT, "expected '<' after 'rule'");
        final List<String> events = new ArrayList<>(2);
        events.add(ident("event type name"));
        while (eat(COMMA)) {
            events.add(ident("event type name"));
        }
        expectCloseAngle();
        final String name = ident("rule name");
        // 'exclusive' is contextual: it is reserved only between a rule name and its body, so the word stays an ordinary identifier everywhere else.
        final boolean exclusive = eatWord("exclusive");
        expect(LBRACE, "expected '{' after rule name");

        expect(KW_CONDITION, "expected 'condition'");
        expect(LBRACE, "expected '{' after 'condition'");
        expect(KW_TRIGGER, "expected 'trigger'");
        expectAssign();
        final Expr trigger = expr();
        expect(SEMI, "expected ';' after trigger expression");
        expect(KW_GUARD, "expected 'guard'");
        expectAssign();
        final Expr guard = expr();
        expect(SEMI, "expected ';' after guard expression");
        expect(RBRACE, "expected '}' to close condition block");

        expect(FATARROW, "expected '=>' between condition and verdict");
        expect(KW_VERDICT, "expected 'verdict' after '=>'");
        expectAssign();
        final Expr verdict = expr();
        expect(SEMI, "expected ';' after verdict expression");
        expect(RBRACE, "expected '}' to close rule '" + name + "'");
        return new Decl.Rule(events, name, trigger, guard, verdict, exclusive, pos);
    }

    private Decl automatonDecl() {
        final Pos pos = pos();
        expect(KW_AUTOMATON, "expected 'automaton'");
        final String name = ident("automaton name");
        String parent = null;
        if (eat(COLON)) {
            parent = ident("parent automaton name");
        }
        expect(LBRACE, "expected '{' after automaton header");
        final List<Decl.Automaton.Item> items = new ArrayList<>(4);
        int priority = 0;
        boolean prioritySeen = false;
        while (!at(RBRACE) && !at(EOF)) {
            final Pos ip = pos();
            // 'priority' is contextual: every other automaton item opens with a keyword, so an identifier in item position can only be this word.
            if (atWord("priority")) {
                advance();
                final boolean negative = eat(MINUS);
                if (!at(INT)) {
                    report("P021", "expected an integer priority but found " + describe());
                    throw Abort.INSTANCE;
                }
                final long magnitude = buf.intValue(cur);
                advance();
                if (prioritySeen) {
                    report("P021", "automaton '" + name + "' declares its priority more than once", ip);
                    throw Abort.INSTANCE;
                }
                if (magnitude > 1_000_000L) {
                    report("P021", "priority magnitude exceeds 1000000", ip);
                    throw Abort.INSTANCE;
                }
                prioritySeen = true;
                priority = (int) (negative ? -magnitude : magnitude);
            } else if (eat(KW_USE)) {
                items.add(new Decl.Automaton.Use(ident("rule name"), ip));
            } else if (eat(KW_OVERRIDE)) {
                expect(LT, "expected '<' after 'override'");
                final String event = ident("event type name");
                expectCloseAngle();
                expect(KW_USE, "expected 'use' after override event");
                items.add(new Decl.Automaton.Override(event, ident("rule name"), ip));
            } else {
                report("P001", "expected 'use' or 'override' but found " + describe());
                throw Abort.INSTANCE;
            }
            expect(SEMI, "expected ';' after automaton item");
        }
        expect(RBRACE, "expected '}' to close automaton '" + name + "'");
        return new Decl.Automaton(name, parent, priority, items, pos);
    }

    // ------------------------------------------------------------------
    // Types
    // ------------------------------------------------------------------

    private TypeRef type() {
        final Pos pos = pos();
        final String head = ident("type name");
        final List<TypeRef> args = new ArrayList<>(0);
        if (eat(LT)) {
            args.add(type());
            while (eat(COMMA)) {
                args.add(type());
            }
            expectCloseAngle();
        }
        TypeRef t = new TypeRef.Named(head, args, pos);
        while (at(LBRACKET)) {
            final Pos bp = pos();
            advance();
            expect(RBRACKET, "expected ']' in array type");
            t = new TypeRef.ArrayOf(t, bp);
        }
        return t;
    }

    // ------------------------------------------------------------------
    // Expressions (precedence-climbing)
    // ------------------------------------------------------------------

    /**
     * Parses a full expression, including any trailing binding blocks. The binding form binds looser than every operator: the block scopes over the entire preceding expression.
     */
    private Expr expr() {
        Expr body = orExpr();
        while (at(KW_WHERE) && kindAt(cur + 1) == LBRACE) {
            body = bindingBlock(body);
        }
        return body;
    }

    private Expr bindingBlock(final Expr body) {
        final Pos p = pos();
        expect(KW_WHERE, "expected 'where'");
        expect(LBRACE, "expected '{' after 'where'");
        final List<Expr.Binding> bindings = new ArrayList<>(4);
        final Set<String> seen = new HashSet<>(8);
        while (!at(RBRACE) && !at(EOF)) {
            final Pos bp = pos();
            if (!at(IDENT)) {
                report("P015", "expected a binding name but found " + describe());
                throw Abort.INSTANCE;
            }
            final String name = buf.lexeme(cur);
            advance();
            expect(ASSIGN, "expected '=' after binding name");
            final Expr value = expr();
            if (!seen.add(name)) {
                report("P016", "duplicate binding '" + name + "'", bp);
            }
            bindings.add(new Expr.Binding(name, value, bp));
            if (!eat(COMMA)) {
                break;
            }
        }
        expect(RBRACE, "expected '}' to close binding block");
        if (bindings.isEmpty()) {
            report("P017", "binding block must contain at least one binding", p);
            throw Abort.INSTANCE;
        }
        return new Expr.Where(body, bindings, p);
    }

    private Expr orExpr() {
        Expr left = andExpr();
        while (at(PIPEPIPE)) {
            final Pos p = pos();
            advance();
            left = new Expr.Binary(BinOp.OR, left, andExpr(), p);
        }
        return left;
    }

    private Expr andExpr() {
        Expr left = eqExpr();
        while (at(AMPAMP)) {
            final Pos p = pos();
            advance();
            left = new Expr.Binary(BinOp.AND, left, eqExpr(), p);
        }
        return left;
    }

    private Expr eqExpr() {
        Expr left = relExpr();
        while (at(EQEQ) || at(BANGEQ)) {
            final BinOp op = at(EQEQ) ? BinOp.EQ : BinOp.NE;
            final Pos p = pos();
            advance();
            left = new Expr.Binary(op, left, relExpr(), p);
        }
        return left;
    }

    private Expr relExpr() {
        Expr left = addExpr();
        while (at(LT) || at(GT) || at(LE) || at(GE) || at(TILDE)) {
            final BinOp op = switch (kind()) {
                case LT -> BinOp.LT;
                case GT -> BinOp.GT;
                case LE -> BinOp.LE;
                case GE -> BinOp.GE;
                default -> BinOp.MATCHES;
            };
            final Pos p = pos();
            advance();
            left = new Expr.Binary(op, left, addExpr(), p);
        }
        return left;
    }

    private Expr addExpr() {
        Expr left = mulExpr();
        while (at(PLUS) || at(MINUS)) {
            final BinOp op = at(PLUS) ? BinOp.ADD : BinOp.SUB;
            final Pos p = pos();
            advance();
            left = new Expr.Binary(op, left, mulExpr(), p);
        }
        return left;
    }

    private Expr mulExpr() {
        Expr left = unary();
        while (at(STAR) || at(SLASH) || at(PERCENT)) {
            final BinOp op = at(STAR) ? BinOp.MUL : at(SLASH) ? BinOp.DIV : BinOp.MOD;
            final Pos p = pos();
            advance();
            left = new Expr.Binary(op, left, unary(), p);
        }
        return left;
    }

    private Expr unary() {
        if (at(BANG)) {
            final Pos p = pos();
            advance();
            return new Expr.Unary(UnOp.NOT, unary(), p);
        }
        if (at(MINUS)) {
            final Pos p = pos();
            advance();
            return new Expr.Unary(UnOp.NEG, unary(), p);
        }
        return postfix();
    }

    private Expr postfix() {
        Expr e = primary();
        while (true) {
            switch (kind()) {
                case LPAREN -> {
                    final Pos p = pos();
                    advance();
                    final List<Expr> args = new ArrayList<>(4);
                    if (!at(RPAREN)) {
                        args.add(expr());
                        while (eat(COMMA)) {
                            args.add(expr());
                        }
                    }
                    expect(RPAREN, "expected ')' to close argument list");
                    e = new Expr.Call(e, args, p);
                }
                case DOT -> {
                    final Pos p = pos();
                    advance();
                    e = new Expr.Member(e, nameLike("member name"), p);
                }
                case COLONCOLON -> {
                    final Pos p = pos();
                    advance();
                    final String seg = ident("path segment");
                    if (e instanceof Expr.NameRef n) {
                        e = new Expr.PathRef(List.of(n.name(), seg), n.pos());
                    } else if (e instanceof Expr.PathRef pr) {
                        final List<String> segs = new ArrayList<>(pr.segments());
                        segs.add(seg);
                        e = new Expr.PathRef(List.copyOf(segs), pr.pos());
                    } else {
                        report("P006", "'::' requires a name path on its left", p);
                        throw Abort.INSTANCE;
                    }
                }
                case LBRACE -> {
                    if (!isConstructible(e)) {
                        return e;
                    }
                    final Pos p = pos();
                    advance();
                    e = new Expr.RecordLit(e, recordBody(), p);
                }
                case KW_WITH -> {
                    final Pos p = pos();
                    advance();
                    expect(LBRACE, "expected '{' after 'with'");
                    e = new Expr.With(e, recordBody(), p);
                }
                case LT -> {
                    if (!(e instanceof Expr.NameRef) && !(e instanceof Expr.PathRef)) {
                        return e;
                    }
                    final List<Expr> args = tryInstantiationArgs();
                    if (args == null) {
                        return e;
                    }
                    e = new Expr.Instantiate(e, args, e.pos());
                }
                default -> {
                    return e;
                }
            }
        }
    }

    private static boolean isConstructible(final Expr e) {
        return e instanceof Expr.NameRef || e instanceof Expr.PathRef
                || e instanceof Expr.Instantiate;
    }

    /**
     * Speculatively parses an instantiation argument list at the current {@code <}. Returns the arguments on success; restores the cursor and returns null on any failure, in which case the {@code <} is left for the relational operator.
     */
    private List<Expr> tryInstantiationArgs() {
        final int save = cur;
        speculationDepth++;
        try {
            advance(); // '<'
            final List<Expr> args = new ArrayList<>(2);
            args.add(addExpr());
            while (eat(COMMA)) {
                args.add(addExpr());
            }
            if (!at(GT)) {
                cur = save;
                return null;
            }
            advance();
            if (!followsInstantiation(kind())) {
                cur = save;
                return null;
            }
            return args;
        } catch (final Abort a) {
            cur = save;
            return null;
        } finally {
            speculationDepth--;
        }
    }

    private static boolean followsInstantiation(final TokenKind k) {
        return switch (k) {
            case LPAREN, LBRACE, RPAREN, RBRACE, RBRACKET,
                 COMMA, SEMI, DOT, FATARROW, KW_WITH, KW_WHERE -> true;
            default -> false;
        };
    }

    private Expr primary() {
        final Pos p = pos();
        switch (kind()) {
            case INT -> {
                final long v = buf.intValue(cur);
                advance();
                return new Expr.IntLit(v, p);
            }
            case REAL -> {
                final double v = buf.realValue(cur);
                advance();
                return new Expr.RealLit(v, p);
            }
            case DURATION -> {
                final String lexeme = buf.lexeme(cur);
                advance();
                try {
                    return new Expr.DurLit(DurationSpec.parse(lexeme), p);
                } catch (final IllegalArgumentException ex) {
                    report("P013", "invalid duration literal: " + ex.getMessage(), p);
                    throw Abort.INSTANCE;
                }
            }
            case TEXT -> {
                final String v = buf.textValue(cur);
                advance();
                return new Expr.TextLit(v, p);
            }
            case RULE_ID -> {
                final String id = buf.lexeme(cur);
                advance();
                return new Expr.RuleLit(id, p);
            }
            case KW_TRUE -> {
                advance();
                return new Expr.BoolLit(true, p);
            }
            case KW_FALSE -> {
                advance();
                return new Expr.BoolLit(false, p);
            }
            case IDENT -> {
                final String name = buf.lexeme(cur);
                advance();
                return new Expr.NameRef(name, p);
            }
            case LPAREN -> {
                return lambdaOrGroup(p);
            }
            case LBRACE -> {
                return listOrAnonymousRecord(p);
            }
            case KW_MATCH -> {
                return matchExpr(p);
            }
            case KW_SELECT -> {
                return selectExpr(p);
            }
            case WILDCARD -> {
                report("P004", "the wildcard is not an expression");
                throw Abort.INSTANCE;
            }
            default -> {
                report("P003", "expected an expression but found " + describe());
                throw Abort.INSTANCE;
            }
        }
    }

    /**
     * Parses a lambda or a parenthesised expression at the current {@code (}. A lambda is recognised by its head alone; its body is parsed afterwards, so a fault in the body abandons the enclosing construct with the diagnostics of the body and is never reparsed as a grouped expression.
     */
    private Expr lambdaOrGroup(final Pos p) {
        final List<String> params = lambdaHead();
        if (params != null) {
            return new Expr.Lambda(params, expr(), p);
        }
        expect(LPAREN, "expected '('");
        final Expr inner = expr();
        expect(RPAREN, "expected ')' to close grouped expression");
        return inner;
    }

    /**
     * Scans a lambda head at the current {@code (}: zero or more identifiers, {@code )}, {@code ->}. The scan reports nothing, so it needs no speculation frame.
     *
     * @return the parameter names with the cursor past the arrow, or null with the cursor restored
     */
    private List<String> lambdaHead() {
        final int save = cur;
        advance(); // '('
        final List<String> params = new ArrayList<>(2);
        boolean wellFormed = true;
        if (at(IDENT)) {
            params.add(buf.lexeme(cur));
            advance();
            while (eat(COMMA)) {
                if (!at(IDENT)) {
                    wellFormed = false;
                    break;
                }
                params.add(buf.lexeme(cur));
                advance();
            }
        }
        if (wellFormed && eat(RPAREN) && eat(ARROW)) {
            return List.copyOf(params);
        }
        cur = save;
        return null;
    }

    private Expr listOrAnonymousRecord(final Pos p) {
        advance(); // '{'
        // Anonymous record: the body opens with ".name =", where the name may be a keyword, matching the record-body field grammar.
        if (at(DOT) && (kindAt(cur + 1) == IDENT || isKeyword(kindAt(cur + 1)))
                && kindAt(cur + 2) == ASSIGN) {
            return new Expr.RecordLit(null, recordBody(), p);
        }
        final List<Expr> items = new ArrayList<>(4);
        if (!at(RBRACE)) {
            items.add(expr());
            while (eat(COMMA)) {
                if (at(RBRACE)) {
                    break; // trailing comma
                }
                items.add(expr());
            }
        }
        expect(RBRACE, "expected '}' to close list literal");
        return new Expr.ListLit(items, p);
    }

    /** Parses record fields up to and including the closing brace. */
    private List<Expr.FieldInit> recordBody() {
        final List<Expr.FieldInit> fields = new ArrayList<>(6);
        final Set<String> seen = new HashSet<>(8);
        while (!at(RBRACE) && !at(EOF)) {
            final Pos fp = pos();
            expect(DOT, "expected '.' to begin a field initializer");
            final String fname = nameLike("field name");
            expectAssign();
            final Expr value = expr();
            if (!seen.add(fname)) {
                report("P010", "duplicate field initializer '." + fname + "'", fp);
            }
            fields.add(new Expr.FieldInit(fname, value, fp));
            if (!eat(COMMA)) {
                break;
            }
        }
        expect(RBRACE, "expected '}' to close record body");
        return fields;
    }

    private Expr matchExpr(final Pos p) {
        expect(KW_MATCH, "expected 'match'");
        expect(LPAREN, "expected '(' after 'match'");
        final Expr subject = expr();
        expect(RPAREN, "expected ')' after match subject");
        expect(LBRACE, "expected '{' to open match arms");
        final List<Expr.Arm> arms = new ArrayList<>(4);
        while (!at(RBRACE) && !at(EOF)) {
            final Pos ap = pos();
            final Pattern pat = pattern();
            Expr guard = null;
            if (eat(KW_WHERE)) {
                guard = expr();
            }
            expect(FATARROW, "expected '=>' in match arm");
            final Expr body = expr();
            arms.add(new Expr.Arm(pat, guard, body, ap));
            if (!eat(COMMA)) {
                break;
            }
        }
        expect(RBRACE, "expected '}' to close match");
        return new Expr.Match(subject, arms, p);
    }

    private Expr selectExpr(final Pos p) {
        expect(KW_SELECT, "expected 'select'");
        expect(LBRACE, "expected '{' after 'select'");
        final List<Expr.Branch> branches = new ArrayList<>(4);
        Expr otherwise = null;
        while (!at(RBRACE) && !at(EOF)) {
            final Pos bp = pos();
            if (eat(KW_OTHERWISE)) {
                expect(FATARROW, "expected '=>' after 'otherwise'");
                otherwise = expr();
                eat(COMMA);
                if (!at(RBRACE)) {
                    report("P018", "'otherwise' must be the final branch of a select", bp);
                    throw Abort.INSTANCE;
                }
                break;
            }
            final Expr cond = expr();
            expect(FATARROW, "expected '=>' in select branch");
            final Expr body = expr();
            branches.add(new Expr.Branch(cond, body, bp));
            if (!eat(COMMA)) {
                break;
            }
        }
        expect(RBRACE, "expected '}' to close select");
        if (otherwise == null) {
            report("P019", "select requires an 'otherwise' branch", p);
            throw Abort.INSTANCE;
        }
        if (branches.isEmpty()) {
            report("P014", "select requires at least one conditional branch", p);
            throw Abort.INSTANCE;
        }
        return new Expr.Select(branches, otherwise, p);
    }

    private Pattern pattern() {
        final Pos p = pos();
        if (at(INT)) {
            final long lo = buf.intValue(cur);
            advance();
            if (eat(DOTDOT)) {
                if (!at(INT)) {
                    report("P008", "expected an integer after '..'");
                    throw Abort.INSTANCE;
                }
                final long hi = buf.intValue(cur);
                advance();
                return new Pattern.RangePat(lo, hi, p);
            }
            return new Pattern.IntPat(lo, p);
        }
        if (at(WILDCARD)) {
            advance();
            return new Pattern.WildPat(p);
        }
        if (at(IDENT)) {
            final List<String> segs = new ArrayList<>(2);
            segs.add(buf.lexeme(cur));
            advance();
            while (eat(COLONCOLON)) {
                segs.add(ident("path segment"));
            }
            return new Pattern.PathPat(List.copyOf(segs), p);
        }
        report("P008", "expected a pattern: integer, range, path, or '_'");
        throw Abort.INSTANCE;
    }

    // ------------------------------------------------------------------
    // Recovery and token machinery
    // ------------------------------------------------------------------

    private void syncTopLevel() {
        final int entered = cur;
        while (!at(EOF)) {
            switch (kind()) {
                case KW_IMPORT, KW_CONST, KW_SCHEMA, KW_MATRIX, KW_TRANSFORM, KW_EXPAND,
                     KW_TEMPLATE, KW_RULE, KW_AUTOMATON -> {
                    if (cur != entered) {
                        return;
                    }
                    advance();
                }
                default -> advance();
            }
        }
    }

    private String ident(final String what) {
        if (at(IDENT)) {
            final String name = buf.lexeme(cur);
            advance();
            return name;
        }
        report("P001", "expected " + what + " but found " + describe());
        throw Abort.INSTANCE;
    }

    private void expect(final TokenKind k, final String message) {
        if (at(k)) {
            advance();
            return;
        }
        report("P001", message + " but found " + describe());
        throw Abort.INSTANCE;
    }

    /** Consumes '=', honouring a pending half of a previously split '>='. */
    private void expectAssign() {
        if (pendingAssignFromGe) {
            pendingAssignFromGe = false;
            return;
        }
        expect(ASSIGN, "expected '='");
    }

    /** Consumes a closing '>' of an angle-bracketed list, splitting '>='. */
    private void expectCloseAngle() {
        if (at(GT)) {
            advance();
            return;
        }
        if (at(GE)) {
            pendingAssignFromGe = true;
            advance();
            return;
        }
        report("P001", "expected '>' but found " + describe());
        throw Abort.INSTANCE;
    }

    private void report(final String code, final String message) {
        report(code, message, pos());
    }

    private void report(final String code, final String message, final Pos p) {
        if (speculationDepth == 0) {
            diags.error(code, p.line(), p.column(), message);
        }
    }

    private boolean eat(final TokenKind k) {
        if (at(k)) {
            advance();
            return true;
        }
        return false;
    }

    private boolean at(final TokenKind k) {
        return kind() == k;
    }

    /** Reports whether the current token is an identifier spelling a contextual word. */
    private boolean atWord(final String word) {
        return at(IDENT) && buf.lexeme(cur).equals(word);
    }

    /** Consumes a contextual word when it is the current token. */
    private boolean eatWord(final String word) {
        if (atWord(word)) {
            advance();
            return true;
        }
        return false;
    }

    private TokenKind kind() {
        return buf.kind(cur);
    }

    private TokenKind kindAt(final int i) {
        return i < buf.size() ? buf.kind(i) : EOF;
    }

    private void advance() {
        if (cur < buf.size() - 1) {
            cur++;
        }
    }

    private Pos pos() {
        return new Pos(buf.line(cur), buf.column(cur));
    }

    private String describe() {
        final TokenKind k = kind();
        return switch (k) {
            case EOF -> "end of input";
            case ERROR -> "invalid token";
            default -> "'" + buf.lexeme(cur) + "'";
        };
    }

    /**
     * Consumes a name in a position where only a name can appear, admitting keywords as ordinary identifiers. Record field names, member-access names, and schema field names are fixed by the preceding token, so a word that elsewhere serves as a keyword is admitted here as a plain name.
     *
     * @param what diagnostic description of the expected name
     * @return the name lexeme
     */
    private String nameLike(final String what) {
        if (at(IDENT) || isKeyword(kind())) {
            final String name = buf.lexeme(cur);
            advance();
            return name;
        }
        report("P001", "expected " + what + " but found " + describe());
        throw Abort.INSTANCE;
    }

    /** Reports whether a token class is a reserved keyword. */
    private static boolean isKeyword(final TokenKind k) {
        return switch (k) {
            case KW_RULE, KW_CONDITION, KW_TRIGGER, KW_GUARD, KW_VERDICT,
                 KW_TEMPLATE, KW_WHERE, KW_AUTOMATON, KW_OVERRIDE, KW_USE,
                 KW_CONST, KW_SCHEMA, KW_MATRIX, KW_ROW, KW_TRANSFORM,
                 KW_EXPAND, KW_MATCH, KW_WITH, KW_TRUE, KW_FALSE,
                 KW_SELECT, KW_OTHERWISE, KW_IMPORT -> true;
            default -> false;
        };
    }
}