package org.synergyst.minutiae.lang.plan;

import org.synergyst.minutiae.lang.ast.Decl;
import org.synergyst.minutiae.lang.diag.Diagnostic;
import org.synergyst.minutiae.lang.diag.DiagnosticSink;
import org.synergyst.minutiae.lang.diag.Diagnostics;
import org.synergyst.minutiae.lang.lex.Lexer;
import org.synergyst.minutiae.lang.parse.Parser;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Resolves import declarations by splicing imported declarations into the importing unit before elaboration.
 *
 * <p>An import is replaced, at its position, by the declarations of the imported source, themselves resolved recursively. The declaration-before-use discipline is therefore preserved: an imported name is visible from the import onward. Each path is spliced at most once per unit, so a source reached along two import chains contributes one copy; an import chain that revisits an active path is a cycle and is rejected.
 *
 * <p>Automaton declarations of an imported source are not spliced. An automaton arms rules for live effect and belongs to the unit that owns it; a library imported by several units would otherwise arm its rules once per importer. Every other declaration kind is spliced, including expansions, so a library may stamp layouts. Duplicate layout keys across units are resolved by the loading service.
 *
 * <p>Paths are relative to the definitions directory and may not escape it. Diagnostics of an imported source are re-reported into the unit's sink with the path prefixed, since positions alone do not identify the file.
 */
public final class Imports {

    /** Supplies the source text of an import path. */
    @FunctionalInterface
    public interface Loader {

        /**
         * Loads a source by relative path.
         *
         * @param path the path as written in the import
         * @return the source text, or null when the path does not resolve
         */
        String load(String path);
    }

    private Imports() {
    }

    /**
     * Resolves every import of a parsed unit.
     *
     * @param origin the unit's own identifier, used for cycle detection
     * @param decls  the parsed declarations
     * @param loader the source loader
     * @param diags  the sink receiving import diagnostics
     * @return the flattened declaration list
     */
    public static List<Decl> resolve(final String origin, final List<Decl> decls,
                                     final Loader loader, final DiagnosticSink diags) {
        final List<Decl> out = new ArrayList<>(decls.size());
        final Set<String> seen = new HashSet<>(8);
        final Deque<String> active = new ArrayDeque<>(4);
        seen.add(origin);
        active.push(origin);
        splice(decls, loader, diags, seen, active, out, true);
        return out;
    }

    private static void splice(final List<Decl> decls, final Loader loader,
                               final DiagnosticSink diags, final Set<String> seen,
                               final Deque<String> active, final List<Decl> out,
                               final boolean root) {
        for (final Decl d : decls) {
            if (!(d instanceof Decl.Import imp)) {
                if (!root && d instanceof Decl.Automaton a) {
                    diags.warning("W005", a.pos().line(), a.pos().column(),
                            active.peek() + ": automaton '" + a.name()
                                    + "' is not armed through an import");
                    continue;
                }
                out.add(d);
                continue;
            }
            final String path = imp.path();
            if (!admissible(path)) {
                diags.error("I003", imp.pos().line(), imp.pos().column(),
                        "import path '" + path + "' must be a relative '.alam' path within"
                                + " the definitions directory");
                continue;
            }
            if (active.contains(path)) {
                diags.error("I002", imp.pos().line(), imp.pos().column(),
                        "import cycle through '" + path + "'");
                continue;
            }
            if (!seen.add(path)) {
                continue;
            }
            final String source = loader.load(path);
            if (source == null) {
                diags.error("I001", imp.pos().line(), imp.pos().column(),
                        "import '" + path + "' does not resolve to a readable source");
                continue;
            }
            final Diagnostics sub = new Diagnostics();
            final List<Decl> imported = Parser.parse(Lexer.lex(source, sub), sub);
            for (final Diagnostic sd : sub.all()) {
                // The snippet is cut from the imported source here: the importing unit holds only its own text and could not attribute the position.
                diags.report(new Diagnostic(sd.severity(), sd.code(), sd.line(), sd.column(),
                        path + ": " + sd.message(), Diagnostic.snippetOf(source, sd.line(), sd.column())));
            }
            active.push(path);
            splice(imported, loader, diags, seen, active, out, false);
            active.pop();
        }
    }

    private static boolean admissible(final String path) {
        if (path == null || path.isBlank() || !path.endsWith(".alam")) {
            return false;
        }
        if (path.startsWith("/") || path.startsWith("\\") || path.indexOf(':') >= 0) {
            return false;
        }
        for (final String segment : path.split("[/\\\\]")) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                return false;
            }
        }
        return true;
    }
}