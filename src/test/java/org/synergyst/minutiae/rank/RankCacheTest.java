package org.synergyst.minutiae.rank;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.RankRow;
import org.synergyst.minutiae.storage.sql.SqlStorage;
import org.synergyst.minutiae.storage.sql.SqliteDialect;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks when the rank cache writes: on a first sighting with a listed rank and on a change, never on a repeat and never for an account that holds no rank.
 */
final class RankCacheTest {

    private static final KernelLogger LOG =
            new KernelLogger(LoggerFactory.getLogger("test"), System.nanoTime(), false);
    private static final RankConfig RANKS = new RankConfig(
            new String[]{"administrator", "moderator"}, new String[]{"p.a", "p.m"}, "staff", "console");
    private static final UUID ANN = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    @TempDir
    Path dir;

    private AsyncScheduler scheduler;
    private SqlStorage storage;
    private RankCache cache;

    @BeforeEach
    void boot() {
        scheduler = new AsyncScheduler(LOG);
        final StorageConfig config = new StorageConfig("SQLITE", "test.db", "127.0.0.1", 3306,
                "minutiae", "minutiae", "", "", 2, 5_000L, 5_000L, false);
        storage = new SqlStorage(LOG, config, new SqliteDialect(), scheduler, dir);
        storage.boot();
        cache = new RankCache(LOG, storage, RANKS);
        cache.boot();
    }

    @AfterEach
    void close() {
        storage.shutdown();
        scheduler.shutdown();
    }

    @Test
    void rankIsWrittenOnlyWhenItChanges() {
        cache.observe(ANN, "Ann", "moderator", 1_000L).join();
        cache.observe(ANN, "Ann", "moderator", 2_000L).join();
        List<RankRow> rows = storage.loadRanks(10).join();
        assertEquals(1, rows.size());
        assertEquals("moderator", rows.get(0).rank());
        // The repeat wrote nothing, so the record keeps the time of the first sighting.
        assertEquals(1_000L, rows.get(0).ts());

        cache.observe(ANN, "Ann", "administrator", 3_000L).join();
        rows = storage.loadRanks(10).join();
        assertEquals(1, rows.size());
        assertEquals("administrator", rows.get(0).rank());
        assertEquals(3_000L, rows.get(0).ts());
        assertEquals("administrator", cache.lastKnown(ANN).rank());
    }

    @Test
    void accountWithoutARankIsRecordedOnlyOnceItLosesOne() {
        cache.observe(BOB, "Bob", "staff", 1_000L).join();
        assertTrue(storage.loadRanks(10).join().isEmpty());
        assertNull(cache.lastKnown(BOB));

        cache.observe(ANN, "Ann", "moderator", 1_000L).join();
        cache.observe(ANN, "Ann", "staff", 2_000L).join();
        assertEquals("staff", storage.loadRanks(10).join().get(0).rank());
        assertEquals("staff", cache.lastKnown(ANN).rank());
    }

    @Test
    void renamedAccountIsRecordedUnderItsNewName() {
        cache.observe(ANN, "Ann", "moderator", 1_000L).join();
        cache.observe(ANN, "Anna", "moderator", 2_000L).join();
        assertEquals("Anna", storage.loadRanks(10).join().get(0).name());
    }

    @Test
    void bootWarmsTheCacheFromStorage() {
        cache.observe(ANN, "Ann", "moderator", 1_000L).join();
        final RankCache fresh = new RankCache(LOG, storage, RANKS);
        assertNull(fresh.lastKnown(ANN));
        fresh.boot();
        assertEquals("moderator", fresh.lastKnown(ANN).rank());
        assertEquals("Ann", fresh.lastKnown(ANN).name());
    }

    @Test
    void commandRootIgnoresTheSlashAndTheNamespace() {
        assertEquals("enforce", RankCache.rootOf("/enforce lift 1"));
        assertEquals("enforce", RankCache.rootOf("/minutiaeenforcement:Enforce info 2"));
        assertEquals("me-ban", RankCache.rootOf("/me-ban"));
        assertEquals("say", RankCache.rootOf("say hi: there"));
    }
}