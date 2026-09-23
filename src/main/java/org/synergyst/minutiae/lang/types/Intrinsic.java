package org.synergyst.minutiae.lang.types;

import java.util.HashMap;
import java.util.Map;

/**
 * The closed set of intrinsic functions.
 *
 * <p>An intrinsic is applied by name and typed by a dedicated rule in the
 * elaborator rather than by a single function type, because several intrinsics
 * are polymorphic over a small family of types: {@code length} over text and
 * lists, {@code min} over every ordered type, {@code map} over any element
 * type. An intrinsic is not a first-class value: it cannot be bound, passed, or
 * composed, only applied. Every intrinsic is pure.
 *
 * <p>A user declaration of the same name shadows the intrinsic within its
 * unit; the name is then resolved as the declaration.
 */
public enum Intrinsic {

    /** {@code concat(Text, Text) -> Text}. */
    CONCAT("concat"),
    /** {@code lower(Text) -> Text}, under the root locale. */
    LOWER("lower"),
    /** {@code upper(Text) -> Text}, under the root locale. */
    UPPER("upper"),
    /** {@code trim(Text) -> Text}. */
    TRIM("trim"),
    /** {@code contains(Text, Text) -> Bool} or {@code contains(T[], T) -> Bool}. */
    CONTAINS("contains"),
    /** {@code starts_with(Text, Text) -> Bool}. */
    STARTS_WITH("starts_with"),
    /** {@code ends_with(Text, Text) -> Bool}. */
    ENDS_WITH("ends_with"),
    /** {@code replace(Text, Text, Text) -> Text}, every literal occurrence. */
    REPLACE("replace"),
    /** {@code substring(Text, Int, Int) -> Text}, half-open, bounds checked. */
    SUBSTRING("substring"),
    /** {@code length(Text) -> Int} or {@code length(T[]) -> Int}. */
    LENGTH("length"),
    /** {@code text(Int | Real | Bool | Duration | Text | Rule | Account | sum) -> Text}. */
    TO_TEXT("text"),
    /** {@code to_real(Int) -> Real}. */
    TO_REAL("to_real"),
    /** {@code round(Real) -> Int}, half away from zero. */
    ROUND("round"),
    /** {@code floor(Real) -> Int}. */
    FLOOR("floor"),
    /** {@code ceil(Real) -> Int}. */
    CEIL("ceil"),
    /** {@code min(T, T) -> T} over Int, Real, Duration. */
    MIN("min"),
    /** {@code max(T, T) -> T} over Int, Real, Duration. */
    MAX("max"),
    /** {@code abs(Int) -> Int} or {@code abs(Real) -> Real}. */
    ABS("abs"),
    /** {@code any(T[], (T) -> Bool) -> Bool}. */
    ANY("any"),
    /** {@code all(T[], (T) -> Bool) -> Bool}. */
    ALL("all"),
    /** {@code filter(T[], (T) -> Bool) -> T[]}. */
    FILTER("filter"),
    /** {@code map(T[], (T) -> U) -> U[]}. */
    MAP("map");

    private static final Map<String, Intrinsic> BY_NAME = new HashMap<>(32);

    static {
        for (final Intrinsic i : values()) {
            BY_NAME.put(i.surface, i);
        }
    }

    private final String surface;

    Intrinsic(final String surface) {
        this.surface = surface;
    }

    /** Returns the surface name by which the intrinsic is applied. */
    public String surface() {
        return surface;
    }

    /**
     * Resolves an intrinsic by surface name.
     *
     * @param name the name
     * @return the intrinsic, or null when the name is not intrinsic
     */
    public static Intrinsic byName(final String name) {
        return BY_NAME.get(name);
    }
}