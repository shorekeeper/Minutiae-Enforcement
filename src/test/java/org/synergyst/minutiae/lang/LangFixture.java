package org.synergyst.minutiae.lang;

import org.synergyst.minutiae.engine.GuardEnvironment;
import org.synergyst.minutiae.lang.ast.Decl;
import org.synergyst.minutiae.lang.diag.Diagnostic;
import org.synergyst.minutiae.lang.diag.Diagnostics;
import org.synergyst.minutiae.lang.eval.Evaluator;
import org.synergyst.minutiae.lang.eval.Value;
import org.synergyst.minutiae.lang.lex.Lexer;
import org.synergyst.minutiae.lang.parse.Parser;
import org.synergyst.minutiae.lang.plan.Planner;
import org.synergyst.minutiae.lang.sem.ElabResult;
import org.synergyst.minutiae.lang.sem.Elaborator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Shared fixtures of the language test suite: phase drivers, diagnostic code
 * extraction, source builders for the verbose total literals, and a
 * deterministic guard environment.
 */
public final class LangFixture {

    /** A rule-registry predicate accepting the canonical test identifiers. */
    public static final Predicate<String> RULES = Set.of("P.1.1", "P.2.1", "P.3.2")::contains;

    private LangFixture() {
    }

    public static List<Decl> parse(final String src, final Diagnostics diags) {
        return Parser.parse(Lexer.lex(src, diags), diags);
    }

    public static ElabResult elaborate(final String src, final Diagnostics diags) {
        return Elaborator.run(parse(src, diags), diags);
    }

    public static Evaluator.Output evaluate(final String src, final Diagnostics diags) {
        return Evaluator.run(elaborate(src, diags), diags);
    }

    public static Planner.Result plan(final String src) {
        return Planner.plan("test.alam", src, RULES);
    }

    public static Planner.Result plan(final String src, final Map<String, String> imports) {
        return Planner.plan("test.alam", src, RULES, imports::get);
    }

    /** Evaluates a source and returns a named constant, asserting success. */
    public static Value constant(final String src, final String name) {
        final Diagnostics diags = new Diagnostics();
        final Evaluator.Output out = evaluate(src, diags);
        assertTrue(diags.all().isEmpty(), () -> "unexpected diagnostics: " + render(diags.all()));
        return out.constants().get(name);
    }

    public static List<String> codes(final List<Diagnostic> diagnostics) {
        final List<String> out = new ArrayList<>(diagnostics.size());
        for (final Diagnostic d : diagnostics) {
            out.add(d.code());
        }
        return out;
    }

    public static String render(final List<Diagnostic> diagnostics) {
        final StringBuilder sb = new StringBuilder();
        for (final Diagnostic d : diagnostics) {
            sb.append(d.render()).append('\n');
        }
        return sb.toString();
    }

    /** Renders a total sanction literal over a bound event {@code e}. */
    public static String sanction(final String measure, final String durationTerm) {
        return sanction(measure, durationTerm, "Annotation::Notify(\"staff\")");
    }

    public static String sanction(final String measure, final String durationTerm,
                                  final String annotations) {
        return """
                Sanction {
                    .target      = e.subject,
                    .cite        = { P.2.1 },
                    .measure     = %s,
                    .duration    = %s,
                    .escalation  = Escalation::None,
                    .annotations = { %s },
                    .attribution = Attribution::System,
                    .dry_run     = DryRun::InheritSafety,
                }""".formatted(measure, durationTerm, annotations);
    }

    /** Renders a total layout literal with injectable field overrides. */
    public static String layout(final String key, final String measure,
                                final String durationTerm, final String escalation,
                                final String annotations) {
        return """
                Layout {
                    .key         = %s,
                    .rule        = P.1.1,
                    .reason      = "reason",
                    .measure     = %s,
                    .duration    = %s,
                    .escalation  = %s,
                    .annotations = %s,
                }""".formatted(key, measure, durationTerm, escalation, annotations);
    }

    /** Renders one atomic chat rule and an automaton arming it. */
    public static String chatRule(final String guard, final String verdict) {
        return """
                rule<Chat> r {
                    condition {
                        trigger = Trigger::Atomic;
                        guard = %s;
                    }
                    => verdict = %s;
                }
                automaton a { use r; }
                """.formatted(guard, verdict);
    }

    /** Deterministic in-memory guard environment. */
    public static final class FakeEnv implements GuardEnvironment {

        public final Map<String, Long> precedent = new HashMap<>();
        public final Map<UUID, Double> scores = new HashMap<>();
        public final Set<UUID> online = new HashSet<>();
        public long clock = 1_000_000L;

        public FakeEnv precedent(final UUID subject, final String rule, final long count) {
            precedent.put(subject + "|" + rule, count);
            return this;
        }

        @Override
        public long precedent(final UUID subject, final String rule) {
            return precedent.getOrDefault(subject + "|" + rule, 0L);
        }

        @Override
        public double fingerprintScore(final UUID subject) {
            return scores.getOrDefault(subject, 0.0d);
        }

        @Override
        public boolean isOnline(final UUID subject) {
            return online.contains(subject);
        }

        @Override
        public long now() {
            return clock;
        }
    }
}