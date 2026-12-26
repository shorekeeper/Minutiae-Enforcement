package org.synergyst.minutiae.storage.sql;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.EvidenceRow;
import org.synergyst.minutiae.storage.SanctionRows;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class EvidenceStoreTest {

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

    private long sanction(final String uuid) {
        return storage.persistSanction(SanctionRows.of(uuid, "MUTE").build(), List.of()).join();
    }

    @Test
    void recordsAreListedOldestFirstWithTheirFieldsIntact() {
        final long id = sanction("u");
        final long first = storage.addEvidence(id, "https://example.org/a?x=1&y=2", "video", "mod", "moderator", 2_000L).join();
        storage.addEvidence(id, "https://example.org/b", "", "admin", null, 3_000L).join();

        final List<EvidenceRow> rows = storage.listEvidence(id).join();
        assertEquals(2, rows.size());
        assertEquals(first, rows.get(0).id());
        assertEquals("https://example.org/a?x=1&y=2", rows.get(0).url());
        assertEquals("video", rows.get(0).type());
        assertEquals("mod", rows.get(0).addedBy());
        assertEquals("moderator", rows.get(0).addedRank());
        assertEquals("", rows.get(1).type());
        // A record made without a rank reads as the empty rank.
        assertEquals("", rows.get(1).addedRank());
        assertTrue(storage.listEvidence(id + 100L).join().isEmpty());
    }

    @Test
    void unknownSanctionTakesNoEvidence() {
        assertEquals(-1L, storage.addEvidence(999_999L, "https://example.org/a", "", "mod", "moderator", 1L).join().longValue());
        assertTrue(storage.listAuditByAction("EVIDENCE_ADD", 10, 0).join().isEmpty());
    }

    @Test
    void removalRequiresTheOwningSanctionAndIsAudited() {
        final long id = sanction("u");
        final long other = sanction("v");
        final long record = storage.addEvidence(id, "https://example.org/a", "log", "mod", "moderator", 2_000L).join();

        assertEquals(0, storage.removeEvidence(other, record, "mod", 3_000L).join().intValue());
        assertEquals(1, storage.removeEvidence(id, record, "mod", 3_000L).join().intValue());
        assertEquals(0, storage.removeEvidence(id, record, "mod", 3_000L).join().intValue());
        assertTrue(storage.listEvidence(id).join().isEmpty());

        assertEquals(1, storage.listAuditByAction("EVIDENCE_ADD", 10, 0).join().size());
        assertEquals("https://example.org/a", storage.listAuditByAction("EVIDENCE_REMOVE", 10, 0).join().get(0).detail());
    }
}