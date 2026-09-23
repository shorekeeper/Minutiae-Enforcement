package org.synergyst.minutiae.storage.migration;

/**
 * Portable column type of a schema operation.
 *
 * <p>Each constant is rendered by the active dialect into a backend-specific
 * declaration. The distinction between {@link #TEXT} and {@link #KEY_TEXT} is
 * load-bearing: a column that participates in a key or index, or that carries a
 * default value, requires a bounded character type on backends whose unbounded
 * text type is not indexable and admits no default.
 */
public enum ColumnType {

    /** Auto-incrementing signed 64-bit surrogate primary key. */
    PK,

    /** Signed 64-bit integer. */
    INT,

    /** Double-precision floating point. */
    REAL,

    /** Unbounded text. Not indexable and admits no default value. */
    TEXT,

    /** Length-bounded text. Indexable and admits a default value. */
    KEY_TEXT
}