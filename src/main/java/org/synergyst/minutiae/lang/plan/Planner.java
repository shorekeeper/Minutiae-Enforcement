package org.synergyst.minutiae.lang.plan;

import org.synergyst.minutiae.lang.ast.Decl;
import org.synergyst.minutiae.lang.diag.Diagnostic;
import org.synergyst.minutiae.lang.diag.Diagnostics;
import org.synergyst.minutiae.lang.eval.Evaluator;
import org.synergyst.minutiae.lang.lex.Lexer;
import org.synergyst.minutiae.lang.lower.Lowering;
import org.synergyst.minutiae.lang.parse.Parser;
import org.synergyst.minutiae.lang.run.Interp;
import org.synergyst.minutiae.lang.sem.ElabResult;
import org.synergyst.minutiae.lang.sem.Elaborator;
import org.synergyst.minutiae.lang.verify.LayoutBinding;
import org.synergyst.minutiae.lang.verify.LayoutUse;
import org.synergyst.minutiae.lang.verify.Verifier;
import org.synergyst.minutiae.lang.verify.VerifyContext;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Predicate;

/**
 * End-to-end planner: compiles one source through every phase and yields the verified, lowered {@link UnitPlan}.
 *
 * <p>Phase order is lexing, parsing, import resolution, elaboration, compile-time evaluation, verification, lowering. All phases share one diagnostic collection. The gating policy is strict at two boundaries: evaluation runs only when the syntactic and semantic phases produced no error, and a plan is published only when evaluation and verification produced no error. A source therefore either yields a complete plan whose every invariant holds, or no plan at all.
 *
 * <p>One family of checks cannot be made while a single source is planned: a sanction issued under a layout is checked against that layout, and the layouts are assembled from the layout file and from the definitions every unit stamps. Planning records such sanctions as layout uses, and {@link #bind} checks them once the layouts are known. A context that already carries the layouts makes {@link #plan} bind at once.
 *
 * <p>Diagnostics of the result carry a source snippet where the position is attributable to the planned text: always for lexing and parsing, and for the later phases only when the unit splices no import, since a spliced declaration keeps the positions of its own file.
 *
 * <p>Planning is confined to the calling thread and holds no state. The caller supplies source text, the rule-registry membership predicate against which citations are verified, the loader through which imports are read, and the enforcement facts sanction descriptors are verified against.
 */
public final class Planner {

    /**
     * Outcome of planning one source.
     *
     * @param plan        the verified plan, or null when planning failed
     * @param diagnostics diagnostics of all phases, in report order
     * @param ok          whether a plan was produced
     * @param uses        the layout uses of the unit's sanction descriptors; empty when planning failed
     * @param flat        whether the unit splices no import, so that every position addresses the planned text
     */
    public record Result(UnitPlan plan, List<Diagnostic> diagnostics, boolean ok, List<LayoutUse> uses, boolean flat) {
    }

    private Planner() {
    }

    /**
     * Plans one source that declares no imports; any import fails to resolve.
     *
     * @param origin     source identifier, typically a file name
     * @param text       source text
     * @param ruleExists membership predicate over the rule registry
     * @return the planning result
     */
    public static Result plan(final String origin, final String text,
                              final Predicate<String> ruleExists) {
        return plan(origin, text, ruleExists, path -> null);
    }

    /**
     * Plans one source outside a running server: descriptors are verified against the built-in catalogue only.
     *
     * @param origin     source identifier, typically a file name
     * @param text       source text
     * @param ruleExists membership predicate over the rule registry
     * @param loader     the import source loader
     * @return the planning result
     */
    public static Result plan(final String origin, final String text,
                              final Predicate<String> ruleExists, final Imports.Loader loader) {
        return plan(origin, text, ruleExists, loader, VerifyContext.standalone());
    }

    /**
     * Plans one source.
     *
     * @param origin     source identifier, typically a file name
     * @param text       source text
     * @param ruleExists membership predicate over the rule registry
     * @param loader     the import source loader
     * @param context    the enforcement facts sanction descriptors are verified against
     * @return the planning result
     */
    public static Result plan(final String origin, final String text,
                              final Predicate<String> ruleExists, final Imports.Loader loader,
                              final VerifyContext context) {
        final Diagnostics diags = new Diagnostics();

        final var tokens = Lexer.lex(text, diags);
        final List<Decl> parsed = Parser.parse(tokens, diags);
        final int syntaxCount = diags.all().size();
        boolean flat = true;
        for (final Decl d : parsed) {
            flat &= !(d instanceof Decl.Import);
        }

        final List<Decl> decls = Imports.resolve(origin, parsed, loader, diags);
        final ElabResult elab = Elaborator.run(decls, diags);
        if (diags.hasErrors()) {
            return failed(diags, text, syntaxCount, flat);
        }

        final Evaluator.Output out = Evaluator.run(elab, diags);
        if (diags.hasErrors()) {
            return failed(diags, text, syntaxCount, flat);
        }

        final List<LayoutUse> uses = Verifier.verify(out, elab.tables(), ruleExists, context, origin, diags);
        if (diags.hasErrors()) {
            return failed(diags, text, syntaxCount, flat);
        }

        final Interp interp = new Interp(elab.tables(), elab.symbols());
        final LinkedHashMap<String, List<RulePlan>> automata =
                Lowering.lowerAutomata(out, interp);
        final UnitPlan plan = new UnitPlan(origin,
                Lowering.lowerLayouts(out), automata, out.priorities(), interp);
        return bind(new Result(plan, decorate(diags.all(), text, syntaxCount, flat), true, uses, flat), text, context);
    }

    /**
     * Checks the layout uses of a planned source against the layouts of a context.
     *
     * @param result  a planning result
     * @param text    the source text the result was planned from, for snippets
     * @param context the enforcement facts, holding the layout lookup
     * @return the result itself when it holds no plan, the context carries no layouts, or nothing is found; otherwise a result carrying the added diagnostics, without a plan when one of them is an error
     */
    public static Result bind(final Result result, final String text, final VerifyContext context) {
        if (!result.ok() || context.layouts() == null || result.uses().isEmpty()) {
            return result;
        }
        final Diagnostics diags = new Diagnostics();
        LayoutBinding.check(result.uses(), context, diags);
        if (diags.all().isEmpty()) {
            return result;
        }
        final List<Diagnostic> all = new ArrayList<>(result.diagnostics());
        for (final Diagnostic d : diags.all()) {
            all.add(result.flat() ? d.withSnippet(Diagnostic.snippetOf(text, d.line(), d.column())) : d);
        }
        final boolean ok = !diags.hasErrors();
        return new Result(ok ? result.plan() : null, List.copyOf(all), ok, result.uses(), result.flat());
    }

    private static Result failed(final Diagnostics diags, final String text, final int syntaxCount,
                                 final boolean flat) {
        return new Result(null, decorate(diags.all(), text, syntaxCount, flat), false, List.of(), flat);
    }

    /** Attaches a snippet to every diagnostic whose position is known to address the planned text. */
    private static List<Diagnostic> decorate(final List<Diagnostic> all, final String text,
                                             final int syntaxCount, final boolean flat) {
        final List<Diagnostic> out = new ArrayList<>(all.size());
        for (int i = 0; i < all.size(); i++) {
            final Diagnostic d = all.get(i);
            final boolean own = i < syntaxCount || flat;
            out.add(d.snippet() == null && own
                    ? d.withSnippet(Diagnostic.snippetOf(text, d.line(), d.column())) : d);
        }
        return List.copyOf(out);
    }
}