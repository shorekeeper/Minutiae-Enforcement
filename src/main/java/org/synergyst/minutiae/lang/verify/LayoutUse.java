package org.synergyst.minutiae.lang.verify;

import org.synergyst.minutiae.lang.ast.Pos;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.time.DurationSpec;

import java.util.List;
import java.util.Objects;

/**
 * What one sanction descriptor asks of the layout it is issued under.
 *
 * <p>The layouts are not known while a unit is verified, so the verifier records this instead of checking, and {@link LayoutBinding} checks it once the layouts are known. Every list holds the statically known alternatives of one field, one per branch of a {@code select} or {@code match}; a field that depends on the event contributes an empty list, and the checks that need it are not made.
 *
 * @param rule     name of the rule whose verdict holds the descriptor, used in diagnostics
 * @param pos      source position of the descriptor
 * @param spanMs   span over which the rule's trigger accrues events, in milliseconds; zero for a trigger that fires on a single event
 * @param keys     layout keys the descriptor may name, never empty
 * @param measures measures the descriptor may ask for
 * @param terms    duration terms the descriptor may carry
 * @param grounds  per statically known annotation list, whether it states a departure ground
 */
public record LayoutUse(String rule, Pos pos, long spanMs, List<String> keys, List<Measure> measures,
                        List<Term> terms, List<Boolean> grounds) {

    public LayoutUse {
        Objects.requireNonNull(rule, "rule");
        Objects.requireNonNull(pos, "pos");
        keys = List.copyOf(keys);
        measures = List.copyOf(measures);
        terms = List.copyOf(terms);
        grounds = List.copyOf(grounds);
    }

    /**
     * One duration term of a descriptor.
     *
     * @param fixed whether the term is {@code Duration::Fixed}; otherwise it is {@code Duration::Permanent}, which under a layout leaves the span to the layout
     * @param span  the fixed span, or null when the term is not fixed or its span depends on the event
     */
    public record Term(boolean fixed, DurationSpec span) {
    }
}