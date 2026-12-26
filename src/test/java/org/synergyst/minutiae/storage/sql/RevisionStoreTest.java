package org.synergyst.minutiae.storage.sql;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.RevisionRow;
import org.synergyst.minutiae.storage.SanctionRows;
import org.synergyst.minutiae.storage.SanctionTraceRow;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks that an amendment records the state it replaces, and only when it changes something.
 */
final class RevisionStoreTest {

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

    @Test
    void amendmentRecordsTheStateItReplaces() {
        final long id = storage.persistSanction(
                SanctionRows.of("u", "MUTE").expiresAt(10_000L).build(), List.of("P.1.1")).join();
        storage.persistTrace(new SanctionTraceRow(id, 0, 0, false, false, -1, 9_000L, 9_000L, false, null, 0L)).join();
        assertTrue(storage.listRevisions(id).join().isEmpty());

        storage.amendSanction(id, "P.3.2", null, 20_000L, List.of("P.1.2", "P.2.4"), "mod", 4_000L).join();
        final RevisionRow first = storage.listRevisions(id).join().get(0);
        assertEquals(id, first.banId());
        assertEquals(4_000L, first.ts());
        assertEquals("mod", first.actor());
        assertEquals("P.2.1", first.rule());
        assertEquals("reason", first.reason());
        assertEquals(10_000L, first.expiresAt());
        assertEquals(List.of("P.1.1"), first.provisions());
        assertFalse(first.provisional());
        assertEquals(0L, first.creditedMs());
        assertEquals("MUTE", first.measure());
        assertTrue(first.active());
        assertEquals(0L, first.startsAt());

        // The second revision holds what the first amendment produced, the credited time included.
        storage.amendSanction(id, null, "other", null, List.of(), "admin", 5_000L).join();
        final List<RevisionRow> rows = storage.listRevisions(id).join();
        assertEquals(2, rows.size());
        assertEquals("P.3.2", rows.get(1).rule());
        assertEquals(20_000L, rows.get(1).expiresAt());
        assertEquals(3_000L, rows.get(1).creditedMs());
        assertEquals(2, rows.get(1).provisions().size());
        assertEquals("admin", rows.get(1).actor());
    }

    @Test
    void amendmentThatRestatesTheCurrentValuesRecordsNothing() {
        final long id = storage.persistSanction(SanctionRows.of("u", "MUTE").build(), List.of()).join();
        storage.amendSanction(id, "P.2.1", "reason", null, List.of(), "mod", 2_000L).join();
        assertTrue(storage.listRevisions(id).join().isEmpty());
    }

    @Test
    void confirmationOfAProvisionalHoldIsRecorded() {
        final long id = storage.persistSanction(SanctionRows.of("u", "QUARANTINE").provisional().build(), List.of()).join();
        storage.amendSanction(id, null, null, null, List.of(), "mod", 2_000L).join();

        final List<RevisionRow> rows = storage.listRevisions(id).join();
        assertEquals(1, rows.size());
        assertTrue(rows.get(0).provisional());
        assertTrue(rows.get(0).provisions().isEmpty());
        // The hold is confirmed by then, so restating it again changes nothing.
        storage.amendSanction(id, null, null, null, List.of(), "mod", 3_000L).join();
        assertEquals(1, storage.listRevisions(id).join().size());
    }
}