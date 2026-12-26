package org.synergyst.minutiae.storage.sql;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class StatementsTest {

    private static Connection open() throws SQLException {
        final Connection c = DriverManager.getConnection("jdbc:sqlite::memory:");
        try (final Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, n INTEGER, flag INTEGER)");
        }
        return c;
    }

    /** Reads one row as "name|n|flag". */
    private static String read(final Connection c, final long id) throws SQLException {
        try (final PreparedStatement ps = c.prepareStatement("SELECT name, n, flag FROM t WHERE id = ?")) {
            ps.setLong(1, id);
            try (final ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1) + "|" + rs.getLong(2) + "|" + rs.getInt(3);
            }
        }
    }

    @Test
    void insertRendersColumnsInOrderOfAddition() {
        assertEquals("INSERT INTO t (name, n, flag) VALUES (?, ?, ?)",
                Statements.insert("t").set("name", "a").set("n", 5L).set("flag", true).sql());
    }

    @Test
    void updateRendersAssignmentsAndPredicate() {
        assertEquals("UPDATE t SET name = ?, n = ? WHERE id = ?",
                Statements.update("t").set("name", "a").set("n", 5L).sql("id = ?"));
    }

    @Test
    void insertBindsValuesAndReturnsTheGeneratedKey() throws SQLException {
        try (final Connection c = open()) {
            final long first = Statements.insert("t").set("n", 5L).set("flag", true).set("name", "a").execute(c);
            final long second = Statements.insert("t").set("name", (String) null).set("n", 0L).set("flag", false).execute(c);
            assertEquals(1L, first);
            assertEquals(2L, second);
            assertEquals("a|5|1", read(c, first));
            try (final Statement st = c.createStatement();
                 final ResultSet rs = st.executeQuery("SELECT name FROM t WHERE id = 2")) {
                assertTrue(rs.next());
                assertNull(rs.getString(1));
            }
        }
    }

    @Test
    void updateBindsTheKeyAfterTheAssignments() throws SQLException {
        try (final Connection c = open()) {
            final long kept = Statements.insert("t").set("name", "a").set("n", 1L).set("flag", false).execute(c);
            final long changed = Statements.insert("t").set("name", "b").set("n", 2L).set("flag", false).execute(c);
            assertEquals(1, Statements.update("t").set("name", "c").set("n", 9L).set("flag", true)
                    .execute(c, "id = ?", changed));
            assertEquals("a|1|0", read(c, kept));
            assertEquals("c|9|1", read(c, changed));
            assertEquals(0, Statements.update("t").set("n", 3L).execute(c, "id = ?", 99L));
        }
    }

    @Test
    void statementsWithoutColumnsAreRejected() {
        assertThrows(IllegalStateException.class, () -> Statements.insert("t").sql());
        assertThrows(IllegalStateException.class, () -> Statements.update("t").sql("id = ?"));
        assertTrue(Statements.update("t").isEmpty());
    }
}