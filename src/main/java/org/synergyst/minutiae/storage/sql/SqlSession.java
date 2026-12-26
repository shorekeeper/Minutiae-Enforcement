package org.synergyst.minutiae.storage.sql;

import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.StorageException;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Execution context shared by the area stores: the connection pool, the asynchronous scheduler, and the dialect.
 *
 * <p>Every store operation runs through one of three entry points. {@link #call} and {@link #run} borrow a connection in autocommit mode for a single statement or for independent reads. {@link #transact} runs its work inside one transaction, commits on normal return, and rolls back on any failure. All three execute on the scheduler, so no caller blocks on I/O; {@link #direct} is the synchronous form for work that is already on a scheduler thread.
 *
 * <p>A failure of the driver is rethrown as a {@link StorageException} naming the operation. The session holds no mutable state and is safe for concurrent use.
 */
final class SqlSession {

    /** Work against a borrowed connection that yields a value. */
    @FunctionalInterface
    interface Work<T> {
        T run(Connection c) throws SQLException;
    }

    /** Work against a borrowed connection that yields nothing. */
    @FunctionalInterface
    interface Action {
        void run(Connection c) throws SQLException;
    }

    /** Maps the current row of a result set to a value. */
    @FunctionalInterface
    interface RowReader<T> {
        T read(ResultSet rs) throws SQLException;
    }

    private final KernelLogger log;
    private final ConnectionPool pool;
    private final AsyncScheduler scheduler;
    private final SqlDialect dialect;

    SqlSession(final KernelLogger log, final ConnectionPool pool, final AsyncScheduler scheduler,
               final SqlDialect dialect) {
        this.log = log;
        this.pool = pool;
        this.scheduler = scheduler;
        this.dialect = dialect;
    }

    /** Returns the diagnostic logger. */
    KernelLogger log() {
        return log;
    }

    /** Returns the active dialect. */
    SqlDialect dialect() {
        return dialect;
    }

    /** Submits a task to the scheduler without borrowing a connection for it. */
    <T> CompletableFuture<T> offload(final Supplier<T> task) {
        return scheduler.supply(task);
    }

    /** Runs value-producing work on the scheduler against an autocommit connection. */
    <T> CompletableFuture<T> call(final String what, final Work<T> work) {
        return scheduler.supply(() -> direct(what, work));
    }

    /** Runs work without a result on the scheduler against an autocommit connection. */
    CompletableFuture<Void> run(final String what, final Action action) {
        return call(what, c -> {
            action.run(c);
            return null;
        });
    }

    /** Runs work on the scheduler inside one transaction: committed on normal return, rolled back on any failure. */
    <T> CompletableFuture<T> transact(final String what, final Work<T> work) {
        return scheduler.supply(() -> {
            final Connection c = pool.borrow();
            try {
                c.setAutoCommit(false);
                final T result = work.run(c);
                c.commit();
                return result;
            } catch (final SQLException e) {
                rollback(c);
                throw new StorageException(what + " failed", e);
            } catch (final RuntimeException e) {
                // Restoring autocommit commits whatever is pending, so an unchecked failure must be rolled back first or its partial writes would be published.
                rollback(c);
                throw e;
            } finally {
                restoreAutoCommit(c);
                pool.release(c);
            }
        });
    }

    /** Runs work on the calling thread against an autocommit connection. The caller must already be off the server main thread. */
    <T> T direct(final String what, final Work<T> work) {
        final Connection c = pool.borrow();
        try {
            return work.run(c);
        } catch (final SQLException e) {
            throw new StorageException(what + " failed", e);
        } finally {
            pool.release(c);
        }
    }

    /** Renders the conflict assignments that overwrite each named column with the value of the row being inserted. */
    SequencedMap<String, String> replacing(final String... columns) {
        final LinkedHashMap<String, String> out = new LinkedHashMap<>(columns.length * 2);
        for (final String column : columns) {
            out.put(column, dialect.incoming(column));
        }
        return out;
    }

    /** Executes a query and maps every row, in result order. The returned list is mutable. */
    static <T> List<T> collect(final PreparedStatement ps, final RowReader<T> reader) throws SQLException {
        final List<T> out = new ArrayList<>();
        try (final ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(reader.read(rs));
            }
        }
        return out;
    }

    /** Executes a query and maps its first row, or returns null when the result is empty. */
    static <T> T first(final PreparedStatement ps, final RowReader<T> reader) throws SQLException {
        try (final ResultSet rs = ps.executeQuery()) {
            return rs.next() ? reader.read(rs) : null;
        }
    }

    /** Executes a query whose first column of the first row is an integer; an empty result reads as zero. */
    static int scalar(final PreparedStatement ps) throws SQLException {
        try (final ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    /** Binds a nullable 64-bit integer. */
    static void setNullableLong(final PreparedStatement ps, final int index, final Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    private void rollback(final Connection c) {
        try {
            c.rollback();
        } catch (final SQLException e) {
            log.error("storage", e, "rollback failed");
        }
    }

    private void restoreAutoCommit(final Connection c) {
        try {
            c.setAutoCommit(true);
        } catch (final SQLException e) {
            log.warn("storage", "failed to restore autocommit: %s", e.getMessage());
        }
    }
}