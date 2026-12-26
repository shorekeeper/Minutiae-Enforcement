package org.synergyst.minutiae.lang.verify;

import org.synergyst.minutiae.annotation.AnnotationSpec;
import org.synergyst.minutiae.annotation.RawAnnotation;
import org.synergyst.minutiae.lang.diag.DiagnosticSink;
import org.synergyst.minutiae.layout.Layout;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.resolve.SanctionResolver;
import org.synergyst.minutiae.time.DurationSpec;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Checks sanction descriptors against the layouts they are issued under.
 *
 * <p>The checks mirror what the resolver refuses when a verdict fires, so each refusal that follows from the definition alone is reported when the definition is loaded:
 * <ul>
 *   <li>{@code R012} - the descriptor names a layout that is not defined or is disabled.</li>
 *   <li>{@code R009} - the system actor must hold the permission of every annotation the layout carries, and the commutation grant when the descriptor asks for a lighter or a harsher measure than the layout's.</li>
 *   <li>{@code R011} - the window over which the rule's trigger accrues events must not exceed the limitation period of the layout's rule, which is the primary rule of the sanction.</li>
 *   <li>{@code R013} - a {@code Duration::Fixed} outside the guideline of the layout requires {@code Annotation::Depart} with a non-blank ground.</li>
 *   <li>{@code R006} - a temporal measure with {@code Duration::Permanent} requires the layout to declare a duration.</li>
 *   <li>{@code W007} - a check could not be established: a fixed span that depends on the event, or several fields varying by branch with an invalid combination among them.</li>
 * </ul>
 *
 * <p>When at most one of the fields a check reads varies by branch, every invalid combination is an error. When several vary, an invalid combination may be excluded by a shared condition, so it is an error only when every combination is invalid.
 *
 * <p>An instance checks the uses of one unit and is discarded.
 */
public final class LayoutBinding {

    private static final String MITIGATE = "minutiae.commute.mitigate";
    private static final String AGGRAVATE = "minutiae.commute.aggravate";

    private final VerifyContext context;
    private final DiagnosticSink diags;
    private final Set<String> reported = new HashSet<>();

    private LayoutBinding(final VerifyContext context, final DiagnosticSink diags) {
        this.context = context;
        this.diags = diags;
    }

    /**
     * Checks layout uses against the layouts of a context. A context without layouts checks nothing.
     *
     * @param uses    the uses recorded while the unit was verified
     * @param context the enforcement facts, holding the layout lookup
     * @param diags   the sink receiving diagnostics
     */
    public static void check(final Collection<LayoutUse> uses, final VerifyContext context,
                             final DiagnosticSink diags) {
        if (context.layouts() == null) {
            return;
        }
        final LayoutBinding binding = new LayoutBinding(context, diags);
        for (final LayoutUse use : uses) {
            binding.checkUse(use);
        }
    }

    private void checkUse(final LayoutUse use) {
        final List<Layout> bound = new ArrayList<>(use.keys().size());
        for (final String key : use.keys()) {
            final Layout layout = context.layouts().apply(key);
            if (layout == null) {
                error("R012", use, "layout '::" + key + "' is not defined or is disabled");
                continue;
            }
            bound.add(layout);
            checkGrants(use, layout);
            checkLimitation(use, layout);
        }
        // The remaining checks compare the layout with the measure; a measure that depends on the event was reported when the unit was verified.
        if (bound.isEmpty() || use.measures().isEmpty()) {
            return;
        }
        checkCommutation(use, bound);
        checkTerms(use, bound);
    }

    /** The resolver demands the permission of every effective annotation, and the annotations of the layout are among them. */
    private void checkGrants(final LayoutUse use, final Layout layout) {
        if (context.grants() == null) {
            return;
        }
        for (final RawAnnotation a : layout.annotations()) {
            final AnnotationSpec spec = context.catalog().byName(a.name());
            if (spec != null && !context.grants().test(spec.permission())) {
                error("R009", use, "the system actor lacks '" + spec.permission() + "', required by @" + a.name()
                        + " of layout '::" + layout.key() + "'");
            }
        }
    }

    private void checkLimitation(final LayoutUse use, final Layout layout) {
        if (use.spanMs() <= 0L || context.limitation() == null || layout.rule() == null) {
            return;
        }
        final long limit = context.limitation().applyAsLong(layout.rule());
        if (limit > 0L && use.spanMs() > limit) {
            error("R011", use, "the trigger window of " + new DurationSpec(use.spanMs(), false).format()
                    + " exceeds the limitation period of " + new DurationSpec(limit, false).format()
                    + " of rule " + layout.rule() + ", the primary rule of layout '::" + layout.key() + "'");
        }
    }

    /** Beside a layout the measure travels as a commutation, which is free toward the layout's own measure and gated by direction otherwise. */
    private void checkCommutation(final LayoutUse use, final List<Layout> bound) {
        if (context.grants() == null) {
            return;
        }
        final Set<String> problems = new LinkedHashSet<>();
        int invalid = 0;
        for (final Layout layout : bound) {
            for (final Measure m : use.measures()) {
                final int cmp = Integer.compare(m.severity(), layout.measure().severity());
                final String node = cmp < 0 ? MITIGATE : cmp > 0 ? AGGRAVATE : null;
                if (node != null && !context.grants().test(node)) {
                    invalid++;
                    problems.add("the system actor lacks '" + node + "', required to commute layout '::" + layout.key()
                            + "' from " + layout.measure() + " to " + m);
                }
            }
        }
        settle("R009", use, problems, invalid, bound.size() * use.measures().size(),
                varying(bound.size(), use.measures().size()),
                "the layout and the measure both vary by branch; the commutation grants are not verified statically");
    }

    private void checkTerms(final LayoutUse use, final List<Layout> bound) {
        if (use.terms().isEmpty()) {
            return;
        }
        // Without a statically known annotation list nothing proves the ground absent, so it is taken as stated.
        final List<Boolean> grounds = use.grounds().isEmpty() ? List.of(Boolean.TRUE) : use.grounds();
        final Set<String> spanless = new LinkedHashSet<>();
        final Set<String> departures = new LinkedHashSet<>();
        int spanlessCount = 0;
        int departureCount = 0;
        boolean opaque = false;
        for (final Layout layout : bound) {
            for (final Measure m : use.measures()) {
                // A measure that is not temporal was judged against its term when the unit was verified; the layout adds nothing to it.
                if (m.temporal() != Measure.Temporal.TEMPORAL) {
                    continue;
                }
                for (final LayoutUse.Term term : use.terms()) {
                    if (!term.fixed()) {
                        if (layout.duration() == null) {
                            spanlessCount++;
                            spanless.add("temporal measure " + m + " under layout '::" + layout.key()
                                    + "' requires Duration::Fixed: the layout declares no duration");
                        }
                        continue;
                    }
                    if (term.span() == null) {
                        opaque |= (layout.duration() != null || layout.escalation().length > 0)
                                && grounds.contains(Boolean.FALSE);
                        continue;
                    }
                    if (!SanctionResolver.departs(layout, term.span())) {
                        continue;
                    }
                    for (final Boolean ground : grounds) {
                        if (!ground) {
                            departureCount++;
                            departures.add("fixed duration " + term.span().format() + " lies outside the guideline of layout '::"
                                    + layout.key() + "'; state the ground with Annotation::Depart");
                        }
                    }
                }
            }
        }
        final int cells = bound.size() * use.measures().size() * use.terms().size();
        settle("R006", use, spanless, spanlessCount, cells,
                varying(bound.size(), use.measures().size(), use.terms().size()),
                "the layout, the measure, and the duration vary by branch; their combinations are not verified statically");
        settle("R013", use, departures, departureCount, cells * grounds.size(),
                varying(bound.size(), use.measures().size(), use.terms().size(), grounds.size()),
                "the fields deciding a departure from the layout guideline vary by branch; their combinations are not verified statically");
        if (opaque) {
            warn(use, "a fixed duration under a layout depends on the event; the layout guideline is not verified statically");
        }
    }

    /** Reports the invalid combinations of one check: as errors when each is reachable or all are invalid, as one warning otherwise. */
    private void settle(final String code, final LayoutUse use, final Set<String> problems, final int invalid,
                        final int total, final int varying, final String doubt) {
        if (invalid == 0) {
            return;
        }
        if (varying <= 1 || invalid == total) {
            for (final String problem : problems) {
                error(code, use, problem);
            }
        } else {
            warn(use, doubt);
        }
    }

    /** Counts the fields that hold more than one alternative. */
    private static int varying(final int... sizes) {
        int n = 0;
        for (final int size : sizes) {
            if (size > 1) {
                n++;
            }
        }
        return n;
    }

    private void error(final String code, final LayoutUse use, final String message) {
        // One literal reached through several instantiations yields several uses; an identical finding is reported once.
        if (reported.add(code + use.pos() + use.rule() + message)) {
            diags.error(code, use.pos().line(), use.pos().column(), "rule '" + use.rule() + "': " + message);
        }
    }

    private void warn(final LayoutUse use, final String message) {
        if (reported.add("W007" + use.pos() + use.rule() + message)) {
            diags.warning("W007", use.pos().line(), use.pos().column(), "rule '" + use.rule() + "': " + message);
        }
    }
}