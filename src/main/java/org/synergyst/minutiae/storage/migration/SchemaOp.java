package org.synergyst.minutiae.storage.migration;

import java.util.List;

/**
 * A single schema operation of a migration.
 *
 * <p>Operations are declarative and dialect-agnostic; the active dialect renders
 * each into a backend-specific statement. Every operation is idempotent when
 * applied through {@link MigrationRunner}: table creation is conditional by
 * statement, column addition and index creation are conditional by catalogue
 * introspection, and seeding ignores an existing row. Idempotency removes the
 * dependence on transactional data-definition language, which not every backend
 * provides.
 */
public sealed interface SchemaOp
        permits SchemaOp.CreateTable, SchemaOp.AddColumn, SchemaOp.CreateIndex, SchemaOp.Seed {

    /**
     * One column of a table.
     *
     * @param name         column name
     * @param type         portable column type
     * @param length       character bound, meaningful only for
     *                     {@link ColumnType#KEY_TEXT}
     * @param notNull      whether the column rejects null
     * @param defaultValue default value as a literal SQL expression, or null
     */
    record Column(String name, ColumnType type, int length,
                  boolean notNull, String defaultValue) {

        /** Returns a nullable unbounded text column. */
        public static Column text(final String name) {
            return new Column(name, ColumnType.TEXT, 0, false, null);
        }

        /** Returns a nullable bounded text column. */
        public static Column key(final String name, final int length) {
            return new Column(name, ColumnType.KEY_TEXT, length, false, null);
        }

        /** Returns a non-null bounded text column. */
        public static Column keyNotNull(final String name, final int length) {
            return new Column(name, ColumnType.KEY_TEXT, length, true, null);
        }

        /** Returns a non-null bounded text column with a default. */
        public static Column keyDefault(final String name, final int length,
                                        final String defaultValue) {
            return new Column(name, ColumnType.KEY_TEXT, length, true, defaultValue);
        }

        /** Returns a nullable integer column. */
        public static Column integer(final String name) {
            return new Column(name, ColumnType.INT, 0, false, null);
        }

        /** Returns a non-null integer column. */
        public static Column integerNotNull(final String name) {
            return new Column(name, ColumnType.INT, 0, true, null);
        }

        /** Returns a non-null integer column with a default. */
        public static Column integerDefault(final String name, final long defaultValue) {
            return new Column(name, ColumnType.INT, 0, true, Long.toString(defaultValue));
        }

        /** Returns a non-null double column. */
        public static Column real(final String name) {
            return new Column(name, ColumnType.REAL, 0, true, null);
        }

        /** Returns the auto-incrementing surrogate primary key column. */
        public static Column pk(final String name) {
            return new Column(name, ColumnType.PK, 0, true, null);
        }
    }

    /**
     * Creates a table when absent.
     *
     * @param table   table name
     * @param columns ordered columns
     * @param extras  table-level constraint clauses, rendered verbatim
     */
    record CreateTable(String table, List<Column> columns, List<String> extras)
            implements SchemaOp {

        /** Returns a table with no table-level constraints. */
        public static CreateTable of(final String table, final Column... columns) {
            return new CreateTable(table, List.of(columns), List.of());
        }
    }

    /**
     * Adds a column when absent.
     *
     * @param table  table name
     * @param column the column to add
     */
    record AddColumn(String table, Column column) implements SchemaOp {
    }

    /**
     * Creates an index when absent.
     *
     * @param name    index name
     * @param table   table name
     * @param columns ordered index columns
     */
    record CreateIndex(String name, String table, List<String> columns) implements SchemaOp {

        /** Returns an index over the supplied columns. */
        public static CreateIndex of(final String name, final String table,
                                     final String... columns) {
            return new CreateIndex(name, table, List.of(columns));
        }
    }

    /**
     * Inserts a row when no row with the same key exists.
     *
     * @param table   table name
     * @param columns ordered columns
     * @param values  literal SQL expressions, parallel to {@code columns}
     */
    record Seed(String table, List<String> columns, List<String> values) implements SchemaOp {
    }
}