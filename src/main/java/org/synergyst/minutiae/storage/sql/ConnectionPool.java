package org.synergyst.minutiae.storage.sql;

import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.StorageException;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Fixed-capacity JDBC connection pool.
 *
 * <p>All connections are opened eagerly at construction and the pool never grows beyond its configured capacity. Idle connections are held in a stack; the most recently released connection is reused first, maximising driver-side cache locality. A borrow that cannot be satisfied within the acquisition timeout fails with a {@link StorageException} rather than blocking indefinitely.
 *
 * <p>When validation on borrow is enabled, a connection is probed before it is handed out and replaced when the probe fails. A server-side idle timeout silently closes long-lived connections, so validation is required on any network-backed backend to prevent a stale connection from surfacing as a spurious operation failure.
 *
 * <p>Capacity is an invariant: every slot taken by a borrow comes back, whatever the borrow's outcome. When a replacement cannot be opened, the slot returns holding the closed connection, the borrow fails, and the next borrow of that slot attempts the replacement again, so the pool recovers by itself once the backend is reachable. A connection is held in the idle stack at most once: releasing a connection that is already idle is ignored, since handing one physical connection to two borrowers would interleave their transactions.
 *
 * <p>Session preparation is delegated to the dialect, which applies the backend's journal, isolation, and lock-wait settings.
 *
 * <p>Access to the idle stack is guarded by a single lock; the pool is safe for concurrent borrow and release.
 */
public final class ConnectionPool implements AutoCloseable {

    private static final int VALIDATE_TIMEOUT_SECONDS = 1;

    private final KernelLogger log;
    private final SqlDialect dialect;
    private final StorageConfig config;
    private final String jdbcUrl;

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition available = lock.newCondition();
    private final ArrayDeque<Connection> free;
    private final Connection[] all;

    private boolean closed;

    /**
     * Opens the pool and eagerly establishes every physical connection.
     *
     * @param log     diagnostic logger
     * @param dialect the active dialect
     * @param config  storage configuration providing capacity and timeouts
     * @param jdbcUrl the connection URL
     * @throws StorageException if any connection cannot be established
     */
    public ConnectionPool(final KernelLogger log, final SqlDialect dialect,
                          final StorageConfig config, final String jdbcUrl) {
        this.log = log;
        this.dialect = dialect;
        this.config = config;
        this.jdbcUrl = jdbcUrl;
        this.free = new ArrayDeque<>(config.maxConnections());
        this.all = new Connection[config.maxConnections()];

        log.trace("pool", "opening %d connection(s) to %s", config.maxConnections(), jdbcUrl);
        for (int i = 0; i < config.maxConnections(); i++) {
            final Connection connection = open();
            all[i] = connection;
            free.push(connection);
        }
        log.info("pool", "connection pool ready (capacity=%d, validate-on-borrow=%b)",
                config.maxConnections(), config.validateOnBorrow());
    }

    private Connection open() {
        try {
            final Connection connection = DriverManager.getConnection(
                    jdbcUrl, dialect.connectionProperties(config));
            connection.setAutoCommit(true);
            dialect.onConnect(connection, config);
            return connection;
        } catch (final SQLException e) {
            throw new StorageException("failed to open connection to " + jdbcUrl, e);
        }
    }

    /**
     * Borrows a connection, waiting up to the acquisition timeout for one to become available.
     *
     * @return a pooled connection; must be returned via {@link #release}
     * @throws StorageException if the pool is closed, the timeout elapses, or a failed connection cannot be replaced
     */
    public Connection borrow() {
        final Connection candidate = take();
        if (!config.validateOnBorrow()) {
            return candidate;
        }
        try {
            if (candidate.isValid(VALIDATE_TIMEOUT_SECONDS)) {
                return candidate;
            }
        } catch (final SQLException probeFailed) {
            log.trace("pool", "validation probe failed: %s", probeFailed.getMessage());
        }
        log.warn("pool", "replacing a connection that failed validation");
        closeQuietly(candidate);
        final Connection replacement;
        try {
            replacement = open();
        } catch (final RuntimeException unreachable) {
            // The slot goes back holding the closed connection: it fails validation on its next borrow, which retries the replacement. Dropping the slot here would shrink the pool by one on every outage.
            release(candidate);
            throw unreachable;
        }
        lock.lock();
        try {
            for (int i = 0; i < all.length; i++) {
                if (all[i] == candidate) {
                    all[i] = replacement;
                    break;
                }
            }
        } finally {
            lock.unlock();
        }
        return replacement;
    }

    private Connection take() {
        lock.lock();
        try {
            long remaining = TimeUnit.MILLISECONDS.toNanos(config.acquireTimeoutMs());
            while (free.isEmpty()) {
                if (closed) {
                    throw new StorageException("connection pool is closed");
                }
                if (remaining <= 0L) {
                    throw new StorageException("connection acquisition timed out after "
                            + config.acquireTimeoutMs() + "ms");
                }
                remaining = available.awaitNanos(remaining);
            }
            return free.pop();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StorageException("interrupted while acquiring connection", e);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns a connection to the pool and signals one waiting borrower. Releasing a connection that is already idle has no effect.
     *
     * @param connection a connection previously obtained from {@link #borrow}
     */
    public void release(final Connection connection) {
        if (connection == null) {
            return;
        }
        lock.lock();
        try {
            if (closed) {
                closeQuietly(connection);
                return;
            }
            // Identity scan over at most the pool capacity. A second push of the same connection would let two borrowers share one physical connection.
            for (final Connection idle : free) {
                if (idle == connection) {
                    log.warn("pool", "connection released twice; the second release is ignored");
                    return;
                }
            }
            free.push(connection);
            available.signal();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void close() {
        lock.lock();
        try {
            if (closed) {
                return;
            }
            closed = true;
            available.signalAll();
        } finally {
            lock.unlock();
        }
        for (final Connection connection : all) {
            closeQuietly(connection);
        }
        log.trace("pool", "all connections closed");
    }

    private void closeQuietly(final Connection connection) {
        try {
            if (connection != null && !connection.isClosed()) {
                connection.close();
            }
        } catch (final SQLException e) {
            log.warn("pool", "connection close failed: %s", e.getMessage());
        }
    }
}