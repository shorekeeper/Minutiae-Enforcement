package org.synergyst.minutiae.rank;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.sql.SqlStorage;
import org.synergyst.minutiae.storage.sql.SqliteDialect;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks who the rank cache reports as staff and which ranks reach a floor.
 */
final class RankReachTest {

    private static final KernelLogger LOG =
            new KernelLogger(LoggerFactory.getLogger("test"), System.nanoTime(), false);
    private static final RankConfig RANKS = new RankConfig(
            new String[]{"administrator", "moderator", "helper"}, new String[]{"p.a", "p.m", "p.h"}, "staff", "console");
    private static final UUID ANN = UUID.fromString("00000000-0000-0000-0000-00000000000c");
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-00000000000d");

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
    void onlyEntriesAreListed() {
        assertTrue(RANKS.listed("helper"));
        assertFalse(RANKS.listed("staff"));
        assertFalse(RANKS.listed("console"));
        assertFalse(RANKS.listed(""));
        assertFalse(RANKS.listed(null));
    }

    @Test
    void staffIsAnAccountLastSeenWithAListedRank() {
        cache.observe(ANN, "Ann", "moderator", 1_000L).join();
        assertTrue(cache.isStaff(ANN));
        assertFalse(cache.isStaff(BOB));
        assertFalse(cache.isStaff(null));

        cache.observe(ANN, "Ann", "staff", 2_000L).join();
        assertFalse(cache.isStaff(ANN));
        assertFalse(cache.reaches(ANN, ""));
    }

    @Test
    void floorAdmitsItselfAndSeniorRanks() {
        cache.observe(ANN, "Ann", "moderator", 1_000L).join();
        assertTrue(cache.reaches(ANN, "helper"));
        assertTrue(cache.reaches(ANN, "moderator"));
        assertFalse(cache.reaches(ANN, "administrator"));
        // A floor that names no entry admits every listed rank.
        assertTrue(cache.reaches(ANN, ""));
        assertTrue(cache.reaches(ANN, "retired"));
        assertFalse(cache.reaches(BOB, ""));
        assertFalse(cache.reaches(null, ""));
    }
}