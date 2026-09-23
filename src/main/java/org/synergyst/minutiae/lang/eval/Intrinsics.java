package org.synergyst.minutiae.lang.eval;

import org.synergyst.minutiae.lang.types.Intrinsic;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Shared evaluation of intrinsic functions for the compile-time evaluator and
 * the runtime interpreter.
 *
 * <p>Both evaluators establish operand types through elaboration, so this class
 * casts without defence and reports only the dynamic faults that types cannot
 * exclude: division-class faults, substring bounds, non-finite reals, and
 * integer overflow. A fault is raised as {@link Fault}, carrying the diagnostic
 * code the caller attributes to its own position.
 *
 * <p>Higher-order intrinsics receive an {@link Applier} through which the
 * caller applies a closure value under its own depth bound and failure
 * discipline.
 */
public final class Intrinsics {

    /** A dynamic fault of an intrinsic, carrying its diagnostic code. */
    public static final class Fault extends RuntimeException {

        private final String code;

        Fault(final String code, final String message) {
            super(message, null, false, false);
            this.code = code;
        }

        /** Returns the diagnostic code. */
        public String code() {
            return code;
        }
    }

    /** Applies a function value to arguments on behalf of an intrinsic. */
    @FunctionalInterface
    public interface Applier {
        Value apply(Value fn, List<Value> args);
    }

    private Intrinsics() {
    }

    /**
     * Evaluates an intrinsic.
     *
     * @param in      the intrinsic
     * @param a       the evaluated arguments, of the arity and types established
     *                by elaboration
     * @param applier applies closure arguments
     * @return the result
     * @throws Fault on a dynamic fault
     */
    public static Value apply(final Intrinsic in, final List<Value> a, final Applier applier) {
        return switch (in) {
            case CONCAT -> new Value.TextV(text(a, 0) + text(a, 1));
            case LOWER -> new Value.TextV(text(a, 0).toLowerCase(Locale.ROOT));
            case UPPER -> new Value.TextV(text(a, 0).toUpperCase(Locale.ROOT));
            case TRIM -> new Value.TextV(text(a, 0).strip());
            case STARTS_WITH -> new Value.BoolV(text(a, 0).startsWith(text(a, 1)));
            case ENDS_WITH -> new Value.BoolV(text(a, 0).endsWith(text(a, 1)));
            case REPLACE -> new Value.TextV(text(a, 0).replace(text(a, 1), text(a, 2)));
            case SUBSTRING -> {
                final String s = text(a, 0);
                final long from = integer(a, 1);
                final long to = integer(a, 2);
                if (from < 0L || to < from || to > s.length()) {
                    throw new Fault("V018", "substring bounds [" + from + ", " + to
                            + ") lie outside a text of length " + s.length());
                }
                yield new Value.TextV(s.substring((int) from, (int) to));
            }
            case LENGTH -> a.get(0) instanceof Value.TextV t
                    ? new Value.IntV(t.value().length())
                    : new Value.IntV(((Value.ListV) a.get(0)).items().size());
            case CONTAINS -> {
                if (a.get(0) instanceof Value.TextV t) {
                    yield new Value.BoolV(t.value().contains(text(a, 1)));
                }
                for (final Value item : ((Value.ListV) a.get(0)).items()) {
                    if (Value.equal(item, a.get(1))) {
                        yield new Value.BoolV(true);
                    }
                }
                yield new Value.BoolV(false);
            }
            case TO_TEXT -> new Value.TextV(render(a.get(0)));
            case TO_REAL -> new Value.RealV((double) integer(a, 0));
            case ROUND -> new Value.IntV(Math.round(finite(a, 0)));
            case FLOOR -> new Value.IntV((long) Math.floor(finite(a, 0)));
            case CEIL -> new Value.IntV((long) Math.ceil(finite(a, 0)));
            case ABS -> switch (a.get(0)) {
                case Value.IntV i -> {
                    try {
                        yield new Value.IntV(Math.absExact(i.value()));
                    } catch (final ArithmeticException e) {
                        throw new Fault("V006", "integer overflow");
                    }
                }
                case Value.RealV r -> new Value.RealV(Math.abs(r.value()));
                default -> throw new Fault("V013", "abs() operand is not numeric");
            };
            case MIN -> compareOrdered(a.get(0), a.get(1)) <= 0 ? a.get(0) : a.get(1);
            case MAX -> compareOrdered(a.get(0), a.get(1)) >= 0 ? a.get(0) : a.get(1);
            case ANY -> {
                for (final Value item : ((Value.ListV) a.get(0)).items()) {
                    if (truth(applier.apply(a.get(1), List.of(item)))) {
                        yield new Value.BoolV(true);
                    }
                }
                yield new Value.BoolV(false);
            }
            case ALL -> {
                for (final Value item : ((Value.ListV) a.get(0)).items()) {
                    if (!truth(applier.apply(a.get(1), List.of(item)))) {
                        yield new Value.BoolV(false);
                    }
                }
                yield new Value.BoolV(true);
            }
            case FILTER -> {
                final List<Value> src = ((Value.ListV) a.get(0)).items();
                final List<Value> out = new ArrayList<>(src.size());
                for (final Value item : src) {
                    if (truth(applier.apply(a.get(1), List.of(item)))) {
                        out.add(item);
                    }
                }
                yield new Value.ListV(List.copyOf(out));
            }
            case MAP -> {
                final List<Value> src = ((Value.ListV) a.get(0)).items();
                final List<Value> out = new ArrayList<>(src.size());
                for (final Value item : src) {
                    out.add(applier.apply(a.get(1), List.of(item)));
                }
                yield new Value.ListV(List.copyOf(out));
            }
        };
    }

    /**
     * Compares two values of one ordered type.
     *
     * @param l the left value
     * @param r the right value
     * @return a negative, zero, or positive integer
     * @throws Fault when the values are not of one ordered type
     */
    public static int compareOrdered(final Value l, final Value r) {
        if (l instanceof Value.IntV a && r instanceof Value.IntV b) {
            return Long.compare(a.value(), b.value());
        }
        if (l instanceof Value.RealV a && r instanceof Value.RealV b) {
            return Double.compare(a.value(), b.value());
        }
        if (l instanceof Value.DurV a && r instanceof Value.DurV b) {
            return Long.compare(a.value().millis(), b.value().millis());
        }
        throw new Fault("V013", "values are not of one ordered type");
    }

    /**
     * Renders a scalar or sum value as text. Reals render in the shortest
     * round-trip decimal form; durations in canonical compact form; sum values
     * as their constructor name.
     */
    public static String render(final Value v) {
        return switch (v) {
            case Value.TextV t -> t.value();
            case Value.IntV i -> Long.toString(i.value());
            case Value.RealV r -> Double.toString(r.value());
            case Value.BoolV b -> b.value() ? "true" : "false";
            case Value.DurV d -> d.value().format();
            case Value.RuleIdV r -> r.id();
            case Value.VariantV vv -> vv.ctor();
            default -> throw new Fault("V013", "value is not renderable as text");
        };
    }

    private static String text(final List<Value> a, final int i) {
        return ((Value.TextV) a.get(i)).value();
    }

    private static long integer(final List<Value> a, final int i) {
        return ((Value.IntV) a.get(i)).value();
    }

    private static double finite(final List<Value> a, final int i) {
        final double d = ((Value.RealV) a.get(i)).value();
        if (!Double.isFinite(d)) {
            throw new Fault("V019", "real value is not finite");
        }
        return d;
    }

    private static boolean truth(final Value v) {
        return ((Value.BoolV) v).value();
    }
}