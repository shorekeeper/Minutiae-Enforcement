package org.synergyst.minutiae.storage.sql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * Builders of single-row write statements.
 *
 * <p>A builder collects "column, value" pairs and derives from them the column list, the placeholders, and the parameter binding, so the three cannot drift apart when a column is added or moved. Table names, column names, and predicate text are compile-time constants of the caller and are rendered verbatim; every value travels as a bound parameter.
 *
 * <p>Three value classes are admitted, matching the column classes of the schema: text (nullable), 64-bit integer, and a flag stored as zero or one. A builder is single-use and confined to the thread that executes it.
 */
final class Statements {

    private Statements() {
    }

    /**
     * Starts an insertion into a table.
     *
     * @param table the table name
     * @return the builder
     */
    static Insert insert(final String table) {
        return new Insert(table);
    }

    /**
     * Starts an update of a table.
     *
     * @param table the table name
     * @return the builder
     */
    static Update update(final String table) {
        return new Update(table);
    }

    /** An insertion of one row. */
    static final class Insert {

        private final String table;
        private final List<String> columns = new ArrayList<>(32);
        private final List<Object> values = new ArrayList<>(32);

        private Insert(final String table) {
            this.table = table;
        }

        /** Adds a text column; a null value is stored as SQL NULL. */
        Insert set(final String column, final String value) {
            columns.add(column);
            values.add(value);
            return this;
        }

        /** Adds an integer column. */
        Insert set(final String column, final long value) {
            columns.add(column);
            values.add(value);
            return this;
        }

        /** Adds a flag column, stored as zero or one. */
        Insert set(final String column, final boolean flag) {
            return set(column, flag ? 1L : 0L);
        }

        /**
         * Renders the statement text.
         *
         * @return the statement, with one placeholder per added column in the order of addition
         * @throws IllegalStateException when no column was added
         */
        String sql() {
            if (columns.isEmpty()) {
                throw new IllegalStateException("insert into " + table + " names no column");
            }
            final StringBuilder sb = new StringBuilder(64 + columns.size() * 16);
            sb.append("INSERT INTO ").append(table).append(" (").append(String.join(", ", columns)).append(") VALUES (");
            for (int i = 0; i < columns.size(); i++) {
                sb.append(i == 0 ? "?" : ", ?");
            }
            return sb.append(')').toString();
        }

        /**
         * Executes the insertion.
         *
         * @param c an open connection
         * @return the generated row identifier, or {@code -1} when the driver reports none
         * @throws SQLException on execution failure
         */
        long execute(final Connection c) throws SQLException {
            try (final PreparedStatement ps = c.prepareStatement(sql(), Statement.RETURN_GENERATED_KEYS)) {
                bind(ps, 1, values);
                ps.executeUpdate();
                try (final ResultSet keys = ps.getGeneratedKeys()) {
                    return keys.next() ? keys.getLong(1) : -1L;
                }
            }
        }
    }

    /** An update of the rows selected by one integer key. */
    static final class Update {

        private final String table;
        private final List<String> columns = new ArrayList<>(8);
        private final List<Object> values = new ArrayList<>(8);

        private Update(final String table) {
            this.table = table;
        }

        /** Adds a text assignment; a null value is stored as SQL NULL. */
        Update set(final String column, final String value) {
            columns.add(column);
            values.add(value);
            return this;
        }

        /** Adds an integer assignment. */
        Update set(final String column, final long value) {
            columns.add(column);
            values.add(value);
            return this;
        }

        /** Adds a flag assignment, stored as zero or one. */
        Update set(final String column, final boolean flag) {
            return set(column, flag ? 1L : 0L);
        }

        /** Reports whether no assignment was added; such an update must not be executed. */
        boolean isEmpty() {
            return columns.isEmpty();
        }

        /**
         * Renders the statement text.
         *
         * @param where the predicate, holding exactly one placeholder for the key
         * @return the statement, with the assignments in the order of addition
         * @throws IllegalStateException when no assignment was added
         */
        String sql(final String where) {
            if (columns.isEmpty()) {
                throw new IllegalStateException("update of " + table + " assigns no column");
            }
            final StringBuilder sb = new StringBuilder(64 + columns.size() * 16);
            sb.append("UPDATE ").append(table).append(" SET ");
            for (int i = 0; i < columns.size(); i++) {
                sb.append(i == 0 ? "" : ", ").append(columns.get(i)).append(" = ?");
            }
            return sb.append(" WHERE ").append(where).toString();
        }

        /**
         * Executes the update.
         *
         * @param c     an open connection
         * @param where the predicate, holding exactly one placeholder for the key
         * @param key   the key bound to the predicate
         * @return the number of rows updated
         * @throws SQLException on execution failure
         */
        int execute(final Connection c, final String where, final long key) throws SQLException {
            try (final PreparedStatement ps = c.prepareStatement(sql(where))) {
                // The key placeholder follows the assignments in the statement text, so it is bound after them.
                ps.setLong(bind(ps, 1, values), key);
                return ps.executeUpdate();
            }
        }
    }

    /** Binds collected values starting at an index and returns the index after the last one. */
    private static int bind(final PreparedStatement ps, final int from, final List<Object> values)
            throws SQLException {
        int i = from;
        for (final Object value : values) {
            if (value instanceof Long number) {
                ps.setLong(i++, number);
            } else {
                // The builders admit text and integers only, so anything else here is text or the null of an absent text.
                ps.setString(i++, (String) value);
            }
        }
        return i;
    }
}