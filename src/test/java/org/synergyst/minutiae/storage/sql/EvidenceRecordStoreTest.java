package org.synergyst.minutiae.storage.sql;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.AuditRow;
import org.synergyst.minutiae.storage.EvidenceRow;
import org.synergyst.minutiae.storage.SanctionRow;
import org.synergyst.minutiae.storage.SanctionRows;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the record-keeping side of evidence: a removal marks the record, a restoration returns it, and a purge erases the record together with every copy of its link the sanction keeps.
 */
final class EvidenceRecordStoreTest {

    private static final String LINK = "https://example.org/a";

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

    /** Reads the stored annotation string, which no storage operation exposes. */
    private String annotationsOf(final long id) throws SQLException {
        try (final Connection c = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("test.db").toAbsolutePath());
             final PreparedStatement ps = c.prepareStatement("SELECT annotations FROM bans WHERE id = ?")) {
            ps.setLong(1, id);
            try (final ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        }
    }

    @Test
    void removedRecordLeavesTheFileButStaysOnRecord() {
        final long id = sanction("u");
        final long record = storage.addEvidence(id, LINK, "video", "mod", "moderator", 2_000L).join();
        assertEquals(1, storage.removeEvidence(id, record, "admin", 3_000L).join().intValue());

        assertTrue(storage.listEvidence(id).join().isEmpty());
        final List<EvidenceRow> all = storage.listAllEvidence(id).join();
        assertEquals(1, all.size());
        assertFalse(all.get(0).onFile());
        assertEquals(3_000L, all.get(0).removedAt());
        assertEquals("admin", all.get(0).removedBy());
        assertEquals(LINK, all.get(0).url());
    }

    @Test
    void restorationReturnsARemovedRecordOnly() {
        final long id = sanction("u");
        final long other = sanction("v");
        final long record = storage.addEvidence(id, LINK, "", "mod", "moderator", 2_000L).join();

        // A record on file has nothing to restore.
        assertEquals(0, storage.restoreEvidence(id, record, "admin", 2_500L).join().intValue());
        storage.removeEvidence(id, record, "mod", 3_000L).join();
        assertEquals(0, storage.restoreEvidence(other, record, "admin", 4_000L).join().intValue());
        assertEquals(1, storage.restoreEvidence(id, record, "admin", 4_000L).join().intValue());
        assertEquals(0, storage.restoreEvidence(id, record, "admin", 4_500L).join().intValue());

        final List<EvidenceRow> rows = storage.listEvidence(id).join();
        assertEquals(1, rows.size());
        assertTrue(rows.get(0).onFile());
        assertNull(rows.get(0).removedBy());
        final List<AuditRow> audit = storage.listAuditByAction("EVIDENCE_RESTORE", 10, 0).join();
        assertEquals(1, audit.size());
        assertEquals(LINK, audit.get(0).detail());
    }

    @Test
    void purgeErasesTheRecordAndEveryCopyOfItsLink() throws SQLException {
        final long id = storage.persistSanction(new SanctionRow("u", "name", null, "P.2.1", "reason", "MUTE", 1_000L, 0L,
                "@evidence(url=" + LINK + ", type=video) @silent", 0L, 0L, "", SanctionRow.Windows.NONE,
                new SanctionRow.Attribution("mod", "mod", null),
                new SanctionRow.Flags(true, false, false, false, true)), List.of()).join();
        final long record = storage.addEvidence(id, LINK, "video", "mod", "moderator", 2_000L).join();
        final long kept = storage.addEvidence(id, "https://example.org/kept", "", "mod", "moderator", 2_500L).join();
        storage.removeEvidence(id, record, "mod", 3_000L).join();

        assertEquals(1, storage.purgeEvidence(id, record, "CONSOLE", 4_000L).join().intValue());
        assertEquals(0, storage.purgeEvidence(id, record, "CONSOLE", 4_500L).join().intValue());

        final List<EvidenceRow> all = storage.listAllEvidence(id).join();
        assertEquals(1, all.size());
        assertEquals(kept, all.get(0).id());
        assertEquals("@evidence(url=[REDACTED], type=video) @silent", annotationsOf(id));

        // The listing is newest first: the record that stays keeps its link, the purged one reads as the marker.
        final List<AuditRow> added = storage.listAuditByAction("EVIDENCE_ADD", 10, 0).join();
        assertEquals("https://example.org/kept", added.get(0).detail());
        assertEquals("[REDACTED]", added.get(1).detail());
        assertEquals("[REDACTED]", storage.listAuditByAction("EVIDENCE_REMOVE", 10, 0).join().get(0).detail());

        final List<AuditRow> purged = storage.listAuditByAction("EVIDENCE_PURGE", 10, 0).join();
        assertEquals(1, purged.size());
        assertEquals("CONSOLE", purged.get(0).actor());
        assertEquals("record #" + record, purged.get(0).detail());
    }

    @Test
    void purgeOfAnUnknownRecordChangesNothing() {
        final long id = sanction("u");
        assertEquals(0, storage.purgeEvidence(id, 999L, "CONSOLE", 2_000L).join().intValue());
        assertTrue(storage.listAuditByAction("EVIDENCE_PURGE", 10, 0).join().isEmpty());
    }
}