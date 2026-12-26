package org.synergyst.minutiae.storage.sql;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.StorageException;

import java.nio.file.Path;
import java.sql.Connection;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class ConnectionPoolTest {

    @Test
    void secondReleaseDoesNotDuplicateTheConnection(@TempDir final Path dir) {
        final KernelLogger log = new KernelLogger(LoggerFactory.getLogger("test"), System.nanoTime(), false);
        final StorageConfig config = new StorageConfig("SQLITE", "pool.db", "127.0.0.1", 3306,
                "minutiae", "minutiae", "", "", 1, 100L, 5_000L, false);
        final SqliteDialect dialect = new SqliteDialect();
        try (ConnectionPool pool = new ConnectionPool(log, dialect, config, dialect.jdbcUrl(config, dir))) {
            final Connection first = pool.borrow();
            pool.release(first);
            pool.release(first);

            final Connection again = pool.borrow();
            assertSame(first, again);
            // The pool holds one connection and it is borrowed, so a further borrow must time out rather than hand the same connection out twice.
            assertThrows(StorageException.class, pool::borrow);
            pool.release(again);
        }
    }
}