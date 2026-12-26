package org.synergyst.minutiae.lang.verify;

import org.synergyst.minutiae.annotation.AnnotationMatrix;
import org.synergyst.minutiae.annotation.AnnotationSpec;
import org.synergyst.minutiae.lang.ast.Expr;
import org.synergyst.minutiae.lang.ast.Pos;
import org.synergyst.minutiae.lang.diag.DiagnosticSink;
import org.synergyst.minutiae.lang.eval.Env;
import org.synergyst.minutiae.lang.eval.Intrinsics;
import org.synergyst.minutiae.lang.eval.Value;
import org.synergyst.minutiae.lang.run.SanctionMaterializer;
import org.synergyst.minutiae.lang.sem.ElabTables;
import org.synergyst.minutiae.lang.sem.Symbol;
import org.synergyst.minutiae.lang.types.Builtins;
import org.synergyst.minutiae.lang.types.Type;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.time.DurationSpec;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Static verifier of the sanction descriptors a verdict can produce.
 *
 * <p>The verifier walks the abstract syntax reachable from a verdict value: the closure body, both sides of a composition, every branch of a {@code select}, every arm of a {@code match}, the bindings and body of a {@code where}, function constants applied by name, and the body a template instantiation selects. Each {@code Sanction} record literal found is checked field by field.
 *
 * <h2>Static values</h2>
 * <p>A field is statically known when it reduces without the event: a literal, a constructor path, a constructor applied to known arguments, a constant, a template parameter of an instantiation whose arguments are known, or a {@code where} binding of such a value. Names bound by a lambda are opaque. A field written as {@code select} or {@code match} contributes one alternative per branch. An instantiation with known arguments selects its specialisation exactly as evaluation does and is walked once per distinct argument vector; an instantiation whose arguments or specialisation bounds are not known is walked through every body with its parameters opaque.
 *
 * <h2>Checks</h2>
 * <ul>
 *   <li>{@code R006} - the temporal invariant. Without a layout a temporal measure requires {@code Duration::Fixed} with a positive span and every other measure requires {@code Duration::Permanent}. With a layout {@code Duration::Permanent} leaves the span to the layout, so only an explicit {@code Duration::Fixed} is checked. {@code Annotation::Tariff} beside a measure that is never temporal is rejected under the same code.</li>
 *   <li>{@code R007} - every annotation must have a catalogue entry, and its parameters, when known, must satisfy the entry's validator.</li>
 *   <li>{@code R008} - the implication closure of the annotation set must be free of conflicts and, without a layout, of unmet requirements; a layout may supply a required companion, so requirements are not checked beside one.</li>
 *   <li>{@code R009} - the system actor must hold the permission of every annotation and of every directive the descriptor materialises to: {@code measure} without a layout, {@code count} for a citation, {@code as} for staff attribution.</li>
 *   <li>{@code R011} - without a layout, the window over which the rule's trigger accrues events must not exceed the limitation period of the primary cited rule; a longer window would sanction conduct the rule no longer reaches.</li>
 *   <li>{@code W006} - {@code Escalation::Steps} without a layout engages escalation with no ladder.</li>
 *   <li>{@code W007} - a check could not be established: a measure or duration that depends on the event, a computed annotation list, measure and duration both varying by branch with an invalid combination among them, or a descriptor built by record update.</li>
 * </ul>
 *
 * <p>A sanction issued under a layout is checked against that layout as well, but the layouts are not known while a unit is verified: they are assembled from the layout file and from the definitions every unit stamps. Such a sanction therefore yields a {@link LayoutUse} carrying what it asks of its layout, and {@link LayoutBinding} makes those checks once the layouts are known.
 *
 * <p>When exactly one of measure and duration varies by branch, every invalid combination is an error, since each branch is reachable beside the constant field. When both vary, an invalid combination may be excluded by a shared condition, so it is an error only when every combination is invalid.
 *
 * <p>An instance verifies one rule and is discarded.
 */
final class SanctionVerifier {

    private static final int MAX_DEPTH = 48;

    /** Static view of a variant expression: its constructor and arguments, an argument being null when it depends on the event. */
    private record Shape(Type.Sum sum, String ctor, List<Value> args) {

        boolean complete() {
            for (final Value v : args) {
                if (v == null) {
                    return false;
                }
            }
            return true;
        }

        Value.VariantV value() {
            return new Value.VariantV(sum, ctor, List.copyOf(args));
        }
    }

    /** Lexical state of the walk: the compile-time environment and the names that are bound only at dispatch. */
    private record Scope(Env env, Set<String> dynamic) {

        Scope shadow(final Collection<String> names) {
            final Set<String> next = new HashSet<>(dynamic);
            next.addAll(names);
            return new Scope(env, next);
        }

        Scope bind(final String name, final Value value) {
            final Env frame = env.child(1);
            frame.bind(name, value);
            if (!dynamic.contains(name)) {
                return new Scope(frame, dynamic);
            }
            final Set<String> next = new HashSet<>(dynamic);
            next.remove(name);
            return new Scope(frame, next);
        }
    }

    /** One alternative of a field after branching constructs are peeled away. */
    private record Leaf(Expr expr, Scope scope) {
    }

    private final String ruleName;
    private final long spanMs;
    private final ElabTables tables;
    private final VerifyContext context;
    private final DiagnosticSink diags;

    private final Set<Value> seenValues = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<String> seenInstances = new HashSet<>();
    private final Set<String> reported = new HashSet<>();
    private final Set<LayoutUse> uses = new LinkedHashSet<>();
    private int depth;

    private SanctionVerifier(final String ruleName, final long spanMs, final ElabTables tables,
                             final VerifyContext context, final DiagnosticSink diags) {
        this.ruleName = ruleName;
        this.spanMs = spanMs;
        this.tables = tables;
        this.context = context;
        this.diags = diags;
    }

    /**
     * Verifies every sanction descriptor reachable from a verdict.
     *
     * @param rule     the rule whose verdict is verified; it is named in diagnostics and its trigger window is checked against limitation periods
     * @param tables   the elaboration side tables
     * @param context  the enforcement facts to verify against
     * @param diags    the sink receiving diagnostics
     * @return the layout uses of the sanctions found, to be checked once the layouts are known
     */
    static List<LayoutUse> verify(final Value.RuleV rule, final ElabTables tables,
                       final VerifyContext context, final DiagnosticSink diags) {
        final SanctionVerifier verifier = new SanctionVerifier(rule.name(), windowOf(rule.trigger()), tables, context, diags);
        verifier.walkValue(rule.verdict());
        return List.copyOf(verifier.uses);
    }

    /** Returns the span over which a trigger accrues events before it fires, or zero for a trigger that fires on a single event. */
    private static long windowOf(final Value.VariantV trigger) {
        return switch (trigger.ctor()) {
            case "Repeated" -> ((Value.DurV) trigger.field(1)).value().millis();
            case "Sequence" -> ((Value.DurV) trigger.field(0)).value().millis();
            default -> 0L;
        };
    }

    // ------------------------------------------------------------------
    // Walk
    // ------------------------------------------------------------------

    private void walkValue(final Value v) {
        switch (v) {
            case Value.ClosureV cl -> {
                if (seenValues.add(cl)) {
                    walk(cl.body(), new Scope(cl.env(), new HashSet<>(cl.params())));
                }
            }
            case Value.ComposeV co -> {
                walkValue(co.outer());
                walkValue(co.inner());
            }
            default -> {
                // Other values carry no syntax to inspect.
            }
        }
    }

    private void walk(final Expr e, final Scope sc) {
        switch (e) {
            case Expr.RecordLit lit -> {
                if (tables.ctorOf.get(lit) instanceof ElabTables.RecC r
                        && r.type().name().equals(Builtins.SANCTION.name())) {
                    checkSanction(lit, sc);
                }
                for (final Expr.FieldInit f : lit.fields()) {
                    walk(f.value(), sc);
                }
            }
            case Expr.With w -> {
                if (tables.typeOf.get(w) instanceof Type.Rec r && r.name().equals(Builtins.SANCTION.name())) {
                    warn(w.pos(), "a sanction built by record update is not verified statically");
                }
                walk(w.base(), sc);
                for (final Expr.FieldInit f : w.fields()) {
                    walk(f.value(), sc);
                }
            }
            case Expr.Lambda lam -> walk(lam.body(), sc.shadow(lam.params()));
            case Expr.Select s -> {
                for (final Expr.Branch b : s.branches()) {
                    walk(b.cond(), sc);
                    walk(b.body(), sc);
                }
                walk(s.otherwise(), sc);
            }
            case Expr.Match m -> {
                walk(m.subject(), sc);
                for (final Expr.Arm arm : m.arms()) {
                    if (arm.guard() != null) {
                        walk(arm.guard(), sc);
                    }
                    walk(arm.body(), sc);
                }
            }
            case Expr.Where w -> walk(w.body(), enter(w, sc, true));
            case Expr.Call c -> {
                walk(c.callee(), sc);
                for (final Expr a : c.args()) {
                    walk(a, sc);
                }
                // A function constant applied by name is followed into its body; the visited set bounds the walk.
                if (c.callee() instanceof Expr.NameRef n && !sc.dynamic().contains(n.name())) {
                    final Value fn = sc.env().lookup(n.name());
                    if (fn != null) {
                        walkValue(fn);
                    }
                }
            }
            case Expr.Instantiate i -> instantiate(i, sc);
            case Expr.Member m -> {
                walk(m.receiver(), sc);
                if (tables.memberKind.get(m) == ElabTables.MemberKind.COMPOSE) {
                    final Value inner = sc.env().lookup(m.name());
                    if (inner != null) {
                        walkValue(inner);
                    }
                }
            }
            case Expr.ListLit list -> {
                for (final Expr item : list.items()) {
                    walk(item, sc);
                }
            }
            case Expr.Binary b -> {
                walk(b.left(), sc);
                walk(b.right(), sc);
            }
            case Expr.Unary u -> walk(u.operand(), sc);
            default -> {
                // Literals and references carry no descriptor.
            }
        }
    }

    /** Builds the scope of a where body. A binding that reduces statically is bound; any other binding makes its name opaque. */
    private Scope enter(final Expr.Where w, final Scope sc, final boolean walkValues) {
        Scope current = sc;
        for (final Expr.Binding b : w.bindings()) {
            if (walkValues) {
                walk(b.value(), current);
            }
            final Value v = value(b.value(), current);
            current = v != null ? current.bind(b.name(), v) : current.shadow(List.of(b.name()));
        }
        return current;
    }

    private void instantiate(final Expr.Instantiate i, final Scope sc) {
        for (final Expr a : i.args()) {
            walk(a, sc);
        }
        if (!(tables.refOf.get(i) instanceof Symbol.TemplateSym tpl) || depth >= MAX_DEPTH) {
            return;
        }
        final List<String> names = new ArrayList<>(tpl.params().size());
        for (final Symbol.TemplateSym.Param p : tpl.params()) {
            names.add(p.name());
        }
        final List<Value> args = new ArrayList<>(i.args().size());
        final StringBuilder key = new StringBuilder(tpl.name()).append('|');
        boolean known = true;
        for (final Expr a : i.args()) {
            final Value v = value(a, sc);
            known &= v != null;
            args.add(v);
            if (v != null) {
                key.append(Value.key(v)).append('|');
            }
        }
        final Expr body = known ? selectBody(tpl, args, sc) : null;
        depth++;
        try {
            if (body == null) {
                // The selected body is not decidable, so every body is walked with the parameters opaque.
                if (seenInstances.add(tpl.name() + "|?")) {
                    final Scope opaque = sc.shadow(names);
                    walk(tpl.body(), opaque);
                    for (final Symbol.TemplateSym.Spec spec : tpl.specs()) {
                        walk(spec.body(), opaque);
                    }
                }
                return;
            }
            // A template that instantiates itself reaches a fixed argument vector or the depth bound; either ends the walk.
            if (!seenInstances.add(key.toString())) {
                return;
            }
            Scope inner = sc;
            for (int k = 0; k < names.size(); k++) {
                inner = inner.bind(names.get(k), args.get(k));
            }
            walk(body, inner);
        } finally {
            depth--;
        }
    }

    /** Selects the body an instantiation evaluates, mirroring evaluation; returns null when a specialisation argument is not statically known. */
    private Expr selectBody(final Symbol.TemplateSym tpl, final List<Value> args, final Scope sc) {
        for (final Symbol.TemplateSym.Spec spec : tpl.specs()) {
            boolean matches = true;
            for (int k = 0; k < spec.args().size() && matches; k++) {
                final Value arg = args.get(k);
                final Boolean hit = switch (spec.args().get(k)) {
                    case Symbol.TemplateSym.AnyArg ignored -> Boolean.TRUE;
                    case Symbol.TemplateSym.GivenArg g -> {
                        final Value given = value(g.value(), sc);
                        yield given == null ? null : Boolean.valueOf(Value.equal(given, arg));
                    }
                    case Symbol.TemplateSym.RangeArg r -> within(value(r.lo(), sc), arg, value(r.hi(), sc));
                };
                if (hit == null) {
                    return null;
                }
                matches = hit;
            }
            if (matches) {
                return spec.body();
            }
        }
        return tpl.body();
    }

    private static Boolean within(final Value lo, final Value v, final Value hi) {
        if (lo == null || hi == null) {
            return null;
        }
        try {
            return Intrinsics.compareOrdered(lo, v) <= 0 && Intrinsics.compareOrdered(v, hi) <= 0;
        } catch (final Intrinsics.Fault unordered) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Static reduction
    // ------------------------------------------------------------------

    private Value value(final Expr e, final Scope sc) {
        return switch (e) {
            case Expr.IntLit x -> new Value.IntV(x.value());
            case Expr.RealLit x -> new Value.RealV(x.value());
            case Expr.BoolLit x -> new Value.BoolV(x.value());
            case Expr.DurLit x -> new Value.DurV(x.value());
            case Expr.TextLit x -> new Value.TextV(x.value());
            case Expr.RuleLit x -> new Value.RuleIdV(x.id());
            case Expr.NameRef n -> sc.dynamic().contains(n.name()) ? null : sc.env().lookup(n.name());
            case Expr.ListLit list -> listValue(list, sc);
            case Expr.PathRef ignored -> variant(e, sc);
            case Expr.Call ignored -> variant(e, sc);
            case Expr.RecordLit ignored -> variant(e, sc);
            default -> null;
        };
    }

    private Value listValue(final Expr.ListLit list, final Scope sc) {
        final List<Value> items = new ArrayList<>(list.items().size());
        for (final Expr item : list.items()) {
            final Value v = value(item, sc);
            if (v == null) {
                return null;
            }
            items.add(v);
        }
        return new Value.ListV(List.copyOf(items));
    }

    private Value variant(final Expr e, final Scope sc) {
        final Shape s = shape(e, sc);
        return s != null && s.complete() ? s.value() : null;
    }

    /** Reduces an expression to a constructor shape; the constructor may be known while an argument is not. */
    private Shape shape(final Expr e, final Scope sc) {
        return switch (e) {
            case Expr.PathRef p -> tables.refOf.get(p) instanceof Symbol.CtorSym c && c.ctor().fields().isEmpty()
                    ? new Shape(c.sum(), c.ctor().name(), List.of()) : null;
            case Expr.Call c -> {
                if (!(c.callee() instanceof Expr.PathRef p) || !(tables.refOf.get(p) instanceof Symbol.CtorSym cs)) {
                    yield null;
                }
                final List<Value> args = new ArrayList<>(c.args().size());
                for (final Expr a : c.args()) {
                    args.add(value(a, sc));
                }
                yield new Shape(cs.sum(), cs.ctor().name(), args);
            }
            case Expr.RecordLit lit -> {
                if (!(tables.ctorOf.get(lit) instanceof ElabTables.VariantC vc)) {
                    yield null;
                }
                final List<Value> args = new ArrayList<>(vc.ctor().fields().size());
                for (final Type.Field field : vc.ctor().fields()) {
                    Value v = null;
                    for (final Expr.FieldInit init : lit.fields()) {
                        if (init.name().equals(field.name())) {
                            v = value(init.value(), sc);
                        }
                    }
                    args.add(v);
                }
                yield new Shape(vc.sum(), vc.ctor().name(), args);
            }
            case Expr.NameRef n -> value(n, sc) instanceof Value.VariantV vv
                    ? new Shape(vv.sum(), vv.ctor(), vv.fields()) : null;
            default -> null;
        };
    }

    private List<Leaf> leaves(final Expr e, final Scope sc) {
        final List<Leaf> out = new ArrayList<>(2);
        collect(e, sc, out);
        return out;
    }

    private void collect(final Expr e, final Scope sc, final List<Leaf> out) {
        switch (e) {
            case Expr.Select s -> {
                for (final Expr.Branch b : s.branches()) {
                    collect(b.body(), sc, out);
                }
                collect(s.otherwise(), sc, out);
            }
            case Expr.Match m -> {
                for (final Expr.Arm arm : m.arms()) {
                    collect(arm.body(), sc, out);
                }
            }
            case Expr.Where w -> collect(w.body(), enter(w, sc, false), out);
            default -> out.add(new Leaf(e, sc));
        }
    }

    /** Returns the shape of every alternative of a field, or null when any alternative has no static constructor. */
    private List<Shape> shapesOf(final Expr e, final Scope sc) {
        final List<Shape> out = new ArrayList<>(2);
        for (final Leaf leaf : leaves(e, sc)) {
            final Shape s = shape(leaf.expr(), leaf.scope());
            if (s == null) {
                return null;
            }
            out.add(s);
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Descriptor checks
    // ------------------------------------------------------------------

    private void checkSanction(final Expr.RecordLit lit, final Scope sc) {
        final Map<String, Expr> fields = new HashMap<>(16);
        for (final Expr.FieldInit f : lit.fields()) {
            fields.put(f.name(), f.value());
        }
        final Pos pos = lit.pos();
        final boolean bare = noLayout(fields.get("layout"), sc);

        final List<Shape> measureShapes = shapesOf(fields.get("measure"), sc);
        final List<Measure> measures = measureShapes == null ? null : new ArrayList<>(measureShapes.size());
        if (measureShapes != null) {
            for (final Shape s : measureShapes) {
                measures.add(Measure.parse(s.ctor()));
            }
        }
        final List<Shape> durations = shapesOf(fields.get("duration"), sc);

        if (measures == null || durations == null) {
            warn(pos, "the measure or the duration depends on the event; the temporal invariant is not verified statically");
        } else {
            final Set<String> problems = new LinkedHashSet<>();
            int invalid = 0;
            for (final Measure m : measures) {
                for (final Shape d : durations) {
                    final String problem = temporal(m, d, bare);
                    if (problem != null) {
                        invalid++;
                        problems.add(problem);
                    }
                }
            }
            final boolean independent = measures.size() == 1 || durations.size() == 1;
            if (invalid > 0 && (independent || invalid == measures.size() * durations.size())) {
                for (final String problem : problems) {
                    error("R006", pos, problem);
                }
            } else if (invalid > 0) {
                warn(pos, "the measure and the duration both vary by branch; their combinations are not verified statically");
            }
        }

        if (bare) {
            final List<Shape> escalations = shapesOf(fields.get("escalation"), sc);
            if (escalations != null) {
                for (final Shape s : escalations) {
                    if (s.ctor().equals("Steps")) {
                        if (reported.add("W006" + pos)) {
                            diags.warning("W006", pos.line(), pos.column(), "rule '" + ruleName
                                    + "': Escalation::Steps without a layout engages escalation with no ladder;"
                                    + " the steps are not transported");
                        }
                        break;
                    }
                }
            }
        }

        boolean computed = false;
        for (final Leaf leaf : leaves(fields.get("annotations"), sc)) {
            final List<Shape> set = annotationSet(leaf);
            if (set == null) {
                computed = true;
            } else {
                checkAnnotations(set, measures, bare, pos);
            }
        }
        if (computed) {
            warn(pos, "the annotation list is computed and is not verified statically");
        }
        checkDirectives(fields, sc, bare, pos);
        checkLimitation(fields, sc, bare, pos);
        if (!bare) {
            noteUse(fields, sc, measures, durations, pos);
        }
    }

    /** Records what a sanction under a layout asks of that layout. A layout that depends on the event cannot be looked up, so it is reported and nothing is recorded. */
    private void noteUse(final Map<String, Expr> fields, final Scope sc, final List<Measure> measures,
                         final List<Shape> durations, final Pos pos) {
        final List<String> keys = new ArrayList<>(2);
        for (final Leaf leaf : leaves(fields.get("layout"), sc)) {
            if (!(value(leaf.expr(), leaf.scope()) instanceof Value.TextV t)) {
                warn(pos, "the layout depends on the event; the sanction is not verified against it statically");
                return;
            }
            // The key is trimmed as materialisation trims it; a blank alternative is a branch without a layout.
            final String key = t.value().trim();
            if (!key.isEmpty() && !keys.contains(key)) {
                keys.add(key);
            }
        }
        final List<LayoutUse.Term> terms = new ArrayList<>(2);
        if (durations != null) {
            for (final Shape d : durations) {
                final boolean fixed = d.ctor().equals("Fixed");
                DurationSpec span = null;
                if (fixed && d.args().get(0) instanceof Value.DurV known) {
                    span = known.value();
                }
                terms.add(new LayoutUse.Term(fixed, span));
            }
        }
        final List<Boolean> grounds = new ArrayList<>(2);
        for (final Leaf leaf : leaves(fields.get("annotations"), sc)) {
            final List<Shape> set = annotationSet(leaf);
            if (set != null) {
                grounds.add(grounded(set));
            }
        }
        uses.add(new LayoutUse(ruleName, pos, spanMs, keys, measures == null ? List.of() : measures, terms, grounds));
    }

    /** Reports whether an annotation set states a departure ground. A ground whose text depends on the event is taken as stated; a blank one states nothing. */
    private static boolean grounded(final List<Shape> set) {
        for (final Shape s : set) {
            if (!s.ctor().equals("Depart")) {
                continue;
            }
            final Value text = s.args().isEmpty() ? null : s.args().get(0);
            if (!(text instanceof Value.TextV t) || !t.value().isBlank()) {
                return true;
            }
        }
        return false;
    }

    /** Reports whether the layout field is provably empty on every alternative. */
    private boolean noLayout(final Expr e, final Scope sc) {
        for (final Leaf leaf : leaves(e, sc)) {
            if (!(value(leaf.expr(), leaf.scope()) instanceof Value.TextV t) || !t.value().trim().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static String temporal(final Measure m, final Shape duration, final boolean bare) {
        if (duration.ctor().equals("Fixed")) {
            if (m.temporal() != Measure.Temporal.TEMPORAL) {
                return "measure " + m + " takes no fixed duration; it requires Duration::Permanent";
            }
            if (duration.args().get(0) instanceof Value.DurV d
                    && (d.value().permanent() || d.value().millis() <= 0L)) {
                return "the fixed duration of measure " + m + " must be positive";
            }
            return null;
        }
        // Beside a layout the permanent term defers to the layout's own duration.
        if (bare && m.temporal() == Measure.Temporal.TEMPORAL) {
            return "temporal measure " + m + " requires Duration::Fixed";
        }
        return null;
    }

    private List<Shape> annotationSet(final Leaf leaf) {
        final List<Shape> out = new ArrayList<>(4);
        if (leaf.expr() instanceof Expr.ListLit list) {
            for (final Expr item : list.items()) {
                final Shape s = shape(item, leaf.scope());
                if (s == null) {
                    return null;
                }
                out.add(s);
            }
            return out;
        }
        if (value(leaf.expr(), leaf.scope()) instanceof Value.ListV lv) {
            for (final Value item : lv.items()) {
                if (!(item instanceof Value.VariantV vv)) {
                    return null;
                }
                out.add(new Shape(vv.sum(), vv.ctor(), vv.fields()));
            }
            return out;
        }
        return null;
    }

    private void checkAnnotations(final List<Shape> set, final List<Measure> measures,
                                  final boolean bare, final Pos pos) {
        long mask = 0L;
        for (final Shape s : set) {
            if (s.ctor().equals("Tariff") && measures != null && neverTemporal(measures)) {
                error("R006", pos, "Annotation::Tariff applies only to temporal measures");
            }
            final String name = SanctionMaterializer.annotationName(s.ctor());
            if (name == null) {
                // The constructor materialises to an override and has no catalogue entry to check.
                continue;
            }
            final AnnotationSpec spec = context.catalog().byName(name);
            if (spec == null) {
                error("R007", pos, "Annotation::" + s.ctor() + " has no catalogue entry '@" + name + "'");
                continue;
            }
            if (s.complete()) {
                final String fault = spec.validator().validate(SanctionMaterializer.annotationToken(s.value()));
                if (fault != null) {
                    error("R007", pos, "@" + name + " " + fault);
                }
            }
            mask |= spec.bit();
            if (context.grants() != null && !context.grants().test(spec.permission())) {
                error("R009", pos, "the system actor lacks '" + spec.permission()
                        + "', required by Annotation::" + s.ctor());
            }
        }
        final AnnotationMatrix matrix = context.matrix();
        if (matrix == null) {
            return;
        }
        final long expanded = matrix.implyClosure(mask);
        final AnnotationMatrix.Conflict conflict = matrix.firstConflict(expanded);
        if (conflict != null) {
            error("R008", pos, "annotations @" + context.catalog().byOrdinal(conflict.left()).name()
                    + " and @" + context.catalog().byOrdinal(conflict.right()).name() + " conflict");
        }
        if (bare) {
            final AnnotationMatrix.Missing missing = matrix.firstMissing(expanded);
            if (missing != null) {
                error("R008", pos, "@" + context.catalog().byOrdinal(missing.requirer()).name()
                        + " requires @" + context.catalog().byOrdinal(missing.required()).name());
            }
        }
    }

    private static boolean neverTemporal(final List<Measure> measures) {
        for (final Measure m : measures) {
            if (m.temporal() == Measure.Temporal.TEMPORAL) {
                return false;
            }
        }
        return true;
    }

    /** Checks the grants behind the directives the descriptor materialises to, beyond its annotations. */
    private void checkDirectives(final Map<String, Expr> fields, final Scope sc,
                                 final boolean bare, final Pos pos) {
        if (context.grants() == null) {
            return;
        }
        if (bare) {
            require("measure", pos, "a sanction without a layout");
        }
        for (final Leaf leaf : leaves(fields.get("cite"), sc)) {
            final boolean cited = leaf.expr() instanceof Expr.ListLit list
                    ? !list.items().isEmpty()
                    : value(leaf.expr(), leaf.scope()) instanceof Value.ListV lv && !lv.items().isEmpty();
            if (cited) {
                require("count", pos, "a citation");
                break;
            }
        }
        for (final Leaf leaf : leaves(fields.get("attribution"), sc)) {
            final Shape s = shape(leaf.expr(), leaf.scope());
            if (s != null && s.ctor().equals("Staff")) {
                require("as", pos, "Attribution::Staff");
                break;
            }
        }
    }

    /** Checks the trigger window against the limitation period of the primary rule. Beside a layout the primary rule is the layout's and is not known here. */
    private void checkLimitation(final Map<String, Expr> fields, final Scope sc,
                                 final boolean bare, final Pos pos) {
        if (!bare || spanMs <= 0L || context.limitation() == null) {
            return;
        }
        for (final Leaf leaf : leaves(fields.get("cite"), sc)) {
            Value first = null;
            if (leaf.expr() instanceof Expr.ListLit list) {
                if (!list.items().isEmpty()) {
                    first = value(list.items().get(0), leaf.scope());
                }
            } else if (value(leaf.expr(), leaf.scope()) instanceof Value.ListV lv && !lv.items().isEmpty()) {
                first = lv.items().get(0);
            }
            if (first instanceof Value.RuleIdV primary) {
                final long limit = context.limitation().applyAsLong(primary.id());
                if (limit > 0L && spanMs > limit) {
                    error("R011", pos, "the trigger window of "
                            + new org.synergyst.minutiae.time.DurationSpec(spanMs, false).format()
                            + " exceeds the limitation period of "
                            + new org.synergyst.minutiae.time.DurationSpec(limit, false).format()
                            + " of rule " + primary.id());
                }
            }
        }
    }

    private void require(final String annotation, final Pos pos, final String what) {
        final AnnotationSpec spec = context.catalog().byName(annotation);
        if (spec != null && !context.grants().test(spec.permission())) {
            error("R009", pos, "the system actor lacks '" + spec.permission() + "', required by " + what);
        }
    }

    // ------------------------------------------------------------------
    // Reporting
    // ------------------------------------------------------------------

    private void error(final String code, final Pos pos, final String message) {
        // The same literal is reached once per instantiation that shares it; an identical finding is reported once per rule.
        if (reported.add(code + pos + message)) {
            diags.error(code, pos.line(), pos.column(), "rule '" + ruleName + "': " + message);
        }
    }

    private void warn(final Pos pos, final String message) {
        if (reported.add("W007" + pos + message)) {
            diags.warning("W007", pos.line(), pos.column(), "rule '" + ruleName + "': " + message);
        }
    }
}