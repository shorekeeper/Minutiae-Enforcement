package org.synergyst.minutiae.storage.sql;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.fingerprint.MatchingSignalRow;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.SanctionRows;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the blocking predicate through both queries that share it: the access lookup and the candidate-signal query, which applies it under two aliases.
 */
final class BlockingPredicateTest {

    private static final int[] TYPES = {0};
    private static final String[] VALUES = {"203.0.113.7"};
    private static final double[] WEIGHTS = {0.5d};

    @TempDir
    Path dir;

    private AsyncScheduler scheduler;
    private SqlStorage storage;

    @BeforeEach
    void boot() {
        final KernelLogger log = new KernelLogger(LoggerFactory.getLogger("test"), System.nanoTime(), false);
        scheduler = new AsyncScheduler(log);
        final StorageConfig config = new StorageConfig("SQLITE", "test.db", "127.0.0.1", 3306,
                "minutiae", "minutiae", "", "", 2, 5_000L, 5_000L, false);
        storage = new SqlStorage(log, config, new SqliteDialect(), scheduler, dir);
        storage.boot();
    }

    @AfterEach
    void close() {
        storage.shutdown();
        scheduler.shutdown();
    }

    private long banned(final String uuid, final String measure, final long expiresAt) {
        final long id = storage.persistSanction(
                SanctionRows.of(uuid, measure).expiresAt(expiresAt).build(), List.of()).join();
        storage.persistSignals(id, TYPES, VALUES, WEIGHTS).join();
        return id;
    }

    @Test
    void expiredSanctionNeitherBlocksNorMatches() {
        banned("u1", "SUSPENSION", 0L);
        banned("u2", "SUSPENSION", 1_500L);

        // Before the expiry both sanctions block and both accounts are candidates.
        assertNotNull(storage.activeConnectionBan("u2", 1_000L).join());
        assertEquals(2, storage.matchingSignals(TYPES, VALUES, 1_000L).join().size());

        assertNotNull(storage.activeConnectionBan("u1", 2_000L).join());
        assertNull(storage.activeConnectionBan("u2", 2_000L).join());
        final List<MatchingSignalRow> rows = storage.matchingSignals(TYPES, VALUES, 2_000L).join();
        assertEquals(1, rows.size());
        assertEquals("u1", rows.get(0).uuid());
    }

    @Test
    void measureThatDoesNotBlockConnectionIsIgnored() {
        banned("u3", "MUTE", 0L);
        assertNull(storage.activeConnectionBan("u3", 2_000L).join());
        assertTrue(storage.matchingSignals(TYPES, VALUES, 2_000L).join().isEmpty());
    }
}