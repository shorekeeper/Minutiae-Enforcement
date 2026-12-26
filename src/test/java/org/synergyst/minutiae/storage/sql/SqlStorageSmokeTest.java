package org.synergyst.minutiae.storage.sql;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.ActiveBan;
import org.synergyst.minutiae.storage.SanctionRow;
import org.synergyst.minutiae.storage.SanctionRows;
import org.synergyst.minutiae.storage.migration.MigrationCatalog;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boots the storage on a file-backed SQLite database and executes statements whose text is assembled at runtime, so a malformed statement fails here rather than on a live login.
 */
final class SqlStorageSmokeTest {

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

    private long persist(final SanctionRow row) {
        return storage.persistSanction(row, List.of()).join();
    }

    @Test
    void assembledStatementsPrepareOnSqlite() {
        assertEquals(MigrationCatalog.targetVersion(), storage.schemaVersion());
        assertTrue(storage.matchingSignals(new int[]{0, 1},
                new String[]{"203.0.113.7", "203.0.113.0/24"}, 1L).join().isEmpty());
        assertTrue(storage.listSanctions("none", 10, 0, false).join().isEmpty());
        assertEquals(0, storage.countSanctions("none", false).join().intValue());
        storage.saveArming("a", true, "staff", 1L).join();
        assertTrue(storage.loadArming().join().get(0).armed());
    }

    @Test
    void provisionalHoldEntersPrecedentOnlyOnceAmended() {
        final long id = persist(SanctionRows.of("u1", "QUARANTINE").provisional().build());
        assertEquals(0, storage.precedent("u1", "P.2.1", 2_000L).join().priorSanctions());
        assertEquals(0, storage.chainPrecedent(id, 2_000L).join().priorSanctions());

        assertTrue(storage.amendSanction(id, null, null, null, List.of(), "mod", 3_000L).join()
                .changes().confirmed());
        assertEquals(1, storage.precedent("u1", "P.2.1", 4_000L).join().priorSanctions());
        assertEquals(1, storage.chainPrecedent(id, 4_000L).join().priorSanctions());
    }

    @Test
    void amendmentReplacesProvisionsAndReportsTheChange() {
        final long id = storage.persistSanction(SanctionRows.of("u6", "MUTE").build(), List.of("P.1.1")).join();
        assertEquals(List.of("P.1.1"), storage.listProvisions(id).join());

        final var result = storage.amendSanction(id, "P.3.2", null, null, List.of("P.1.2", "P.2.4"), "mod", 2_000L).join();
        assertEquals("P.2.1", result.changes().ruleFrom());
        assertEquals("P.3.2", result.changes().ruleTo());
        assertEquals(2, result.changes().provisions());
        assertEquals(2, storage.listProvisions(id).join().size());
    }

    @Test
    void appealRoundClosesAndRestartsOnReopening() {
        final long id = persist(SanctionRows.of("u4", "MUTE").build());
        final long first = storage.fileAppeal(new org.synergyst.minutiae.storage.AppealFiling(id, "u4", "name",
                org.synergyst.minutiae.storage.PartyRole.SUBJECT, org.synergyst.minutiae.storage.AppealGround.MERITS,
                "text", 2_000L)).join().appealId();
        storage.decideAppeal(first, "DENIED", null, "reviewer", 3_000L).join();
        assertEquals(1, storage.appealRound(id).join().size());
        assertEquals("reviewer", storage.appealRound(id).join().get(0).reviewer());

        assertEquals(1, storage.closeAppeals(id, "reviewer", 3_000L, "limit").join().intValue());
        assertEquals(0, storage.closeAppeals(id, "reviewer", 3_000L, "limit").join().intValue());
        assertEquals(0, storage.findSanction(id).join().appealable());

        assertEquals(1, storage.reopenAppeals(id, "admin", 4_000L, null).join().intValue());
        assertEquals(1, storage.findSanction(id).join().appealable());
        assertTrue(storage.appealRound(id).join().isEmpty());
        assertTrue(storage.appealRound(999_999L).join().isEmpty());
    }

    @Test
    void expungedSanctionIsHiddenFromDirectLookup() {
        final long hiddenId = persist(SanctionRows.of("u5", "MUTE").expungeAt(1L).build());
        final long shownId = persist(SanctionRows.of("u5", "WARN").build());

        assertNull(storage.findVisibleSanction(hiddenId).join());
        assertNotNull(storage.findSanction(hiddenId).join());
        assertEquals(shownId, storage.findVisibleSanction(shownId).join().id());

        assertEquals(1, storage.listSanctions("u5", 10, 0, false).join().size());
        assertEquals(2, storage.listSanctions("u5", 10, 0, true).join().size());
        assertEquals(2, storage.listByStaff("mod", 10, 0).join().size());
        assertEquals(1, storage.listRecent(1, 1).join().size());
    }

    @Test
    void connectionBanCarriesItsCaseAndIssuer() {
        final long id = persist(SanctionRows.of("u2", "SUSPENSION").staff("SYSTEM").build());
        final ActiveBan ban = storage.activeConnectionBan("u2", 2_000L).join();
        assertNotNull(ban);
        assertEquals(id, ban.id());
        assertTrue(ban.appealable());
        assertEquals("mod", storage.findSanction(id).join().issuer());

        // A row recorded without an issuer falls back to the attributed staff name.
        final long legacy = persist(SanctionRows.of("u3", "WARN").issuedBy("").build());
        assertEquals("mod", storage.findSanction(legacy).join().issuer());
    }
}