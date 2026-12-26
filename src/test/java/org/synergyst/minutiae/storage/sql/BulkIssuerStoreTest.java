package org.synergyst.minutiae.storage.sql;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.SanctionRows;
import org.synergyst.minutiae.storage.Storage;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Exercises the bulk criteria that name a person: the issuing sender, with its fallback for rows recorded without one, and the attributed staff name.
 */
final class BulkIssuerStoreTest {

    @TempDir
    Path dir;

    private AsyncScheduler scheduler;
    private SqlStorage storage;

    private long attributed;
    private long own;
    private long legacy;
    private long borrowed;
    private long other;

    @BeforeEach
    void boot() {
        final KernelLogger log = new KernelLogger(LoggerFactory.getLogger("test"), System.nanoTime(), false);
        scheduler = new AsyncScheduler(log);
        final StorageConfig config = new StorageConfig("SQLITE", "test.db", "127.0.0.1", 3306,
                "minutiae", "minutiae", "", "", 2, 5_000L, 5_000L, false);
        storage = new SqlStorage(log, config, new SqliteDialect(), scheduler, dir);
        storage.boot();

        attributed = row("u1", "Junior", "Ann");
        own = row("u2", "Ann", "Ann");
        legacy = row("u3", "Ann", "");
        borrowed = row("u4", "Ann", "Bob");
        other = row("u5", "Bob", "Bob");
    }

    @AfterEach
    void close() {
        storage.shutdown();
        scheduler.shutdown();
    }

    private long row(final String uuid, final String staff, final String issuedBy) {
        return storage.persistSanction(
                SanctionRows.of(uuid, "MUTE").staff(staff).issuedBy(issuedBy).build(), List.of()).join();
    }

    private long liftedAt(final long id) {
        return storage.findSanction(id).join().liftedAt();
    }

    @Test
    void issuerCriterionMatchesTheIssuingSenderAndLegacyRows() {
        assertEquals(3, storage.countLiftable(Storage.BulkCriterion.ISSUER, "Ann").join().intValue());
        assertEquals(3, storage.bulkLift(Storage.BulkCriterion.ISSUER, "Ann", "admin", 5_000L, "abuse").join().intValue());

        assertEquals(5_000L, liftedAt(attributed));
        assertEquals(5_000L, liftedAt(own));
        assertEquals(5_000L, liftedAt(legacy));
        // A sanction another sender issued under the name is not that name's to answer for.
        assertEquals(0L, liftedAt(borrowed));
        assertEquals(0L, liftedAt(other));

        assertEquals(0, storage.countLiftable(Storage.BulkCriterion.ISSUER, "Ann").join().intValue());
        assertEquals("issuer=Ann count=3 reason=abuse",
                storage.listAuditByAction("BULK_LIFT", 10, 0).join().get(0).detail());
    }

    @Test
    void staffCriterionStillMatchesTheAttributedName() {
        assertEquals(3, storage.countLiftable(Storage.BulkCriterion.STAFF, "Ann").join().intValue());
        assertEquals(3, storage.bulkLift(Storage.BulkCriterion.STAFF, "Ann", "admin", 5_000L, null).join().intValue());

        assertEquals(0L, liftedAt(attributed));
        assertEquals(5_000L, liftedAt(own));
        assertEquals(5_000L, liftedAt(legacy));
        assertEquals(5_000L, liftedAt(borrowed));
        assertEquals(0L, liftedAt(other));
    }
}