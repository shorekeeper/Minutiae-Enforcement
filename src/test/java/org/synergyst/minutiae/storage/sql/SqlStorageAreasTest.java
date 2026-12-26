package org.synergyst.minutiae.storage.sql;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.AddressRow;
import org.synergyst.minutiae.storage.FiringRow;
import org.synergyst.minutiae.storage.PruneResult;
import org.synergyst.minutiae.storage.RetentionConfig;
import org.synergyst.minutiae.storage.RuleSyncResult;
import org.synergyst.minutiae.storage.SanctionRows;
import org.synergyst.minutiae.storage.SanctionTraceRow;
import org.synergyst.minutiae.storage.Storage;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Executes at least one write and one read of every area store on a file-backed SQLite database, so a statement that does not prepare, or a parameter bound out of order, fails here.
 */
final class SqlStorageAreasTest {

    private static final long DAY = 86_400_000L;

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

    private long sanction(final String uuid, final String measure) {
        return storage.persistSanction(SanctionRows.of(uuid, measure).build(), List.of()).join();
    }

    @Test
    void pingReportsTheSchemaVersion() {
        assertTrue(storage.ping().join().ok());
        assertEquals(storage.schemaVersion(), storage.ping().join().schemaVersion());
    }

    @Test
    void directoryRoundTrips() {
        final RuleSyncResult first = storage.syncRuleCache(
                new String[]{"P.1.1", "P.2.1"}, new String[]{"a", "b"}, new int[]{1, 2}).join();
        assertEquals(2, first.added());
        final RuleSyncResult second = storage.syncRuleCache(
                new String[]{"P.1.1"}, new String[]{"a2"}, new int[]{9}).join();
        assertEquals(1, second.changed());
        assertEquals(1, second.removed());
        assertEquals(1, storage.stats().join().totalRules());

        assertTrue(storage.getVerbose("u").join());
        storage.setVerbose("u", false).join();
        assertFalse(storage.getVerbose("u").join());

        storage.recordUsername("u", "Bob", 1L).join();
        assertEquals("Bob", storage.resolveName("u").join());
        assertEquals("u", storage.resolveUuidByName("bob").join());
        assertEquals("Bob", storage.warmNames(10).join().get("u"));
        assertNull(storage.resolveName("nobody").join());
    }

    @Test
    void directivesRoundTrip() {
        assertEquals(-1L, storage.directiveCursor("s1").join().longValue());
        final long id = storage.publishDirective("s1", null, "KICK", "u", "r", 1_000L, 5_000L).join();
        assertTrue(storage.pollDirectives("s1", 0L, 2_000L, 10).join().isEmpty());
        assertEquals(1, storage.pollDirectives("s2", 0L, 2_000L, 10).join().size());
        storage.saveDirectiveCursor("s2", id).join();
        assertEquals(id, storage.directiveCursor("s2").join().longValue());
        assertEquals(id, storage.maxDirectiveId().join().longValue());
        assertEquals(1, storage.purgeDirectives(10_000L).join().intValue());
    }

    @Test
    void auditRecordsRoundTripAndPrune() {
        final long id = sanction("u", "MUTE");
        storage.recordAudit(id, "NOTE", "mod", 1L, "detail").join();
        assertEquals(1, storage.listAudit(id, 10, 0).join().size());
        assertEquals(1, storage.listAudit(null, 10, 0).join().size());
        assertEquals(id, storage.listAuditByAction("NOTE", 10, 0).join().get(0).banId().longValue());
        assertTrue(storage.addCaseNote(id, "u", "mod", "text", 1L).join() > 0L);

        storage.persistTranscript(id, new long[]{1L, 2L}, new String[]{"a", "b"}).join();
        assertEquals("b", storage.listTranscript(id).join().get(1).body());

        storage.persistTrace(new SanctionTraceRow(id, 1, 0, false, true, 1, 5L, 6L, false, null, 0L)).join();
        storage.persistTrace(new SanctionTraceRow(id, 2, 0, false, true, 1, 5L, 7L, false, null, 0L)).join();
        assertEquals(7L, storage.findTrace(id).join().finalMs());

        storage.recordFiring(new FiringRow("a", "r", "CHAT", "u", "ISSUED", false, id, 1L)).join();
        storage.recordFiring(new FiringRow("a", "r", "CHAT", null, "REJECTED", false, null, 2L)).join();
        assertEquals(1, storage.automatonStats(10).join().get(0).issued());
        assertNull(storage.listFirings("a", 10, 0).join().get(0).banId());

        final PruneResult pruned = storage.pruneRetention(
                new RetentionConfig(true, 1L, 1, 1, 1, 1, 1, 1, 100), 10L * DAY).join();
        assertEquals(1, pruned.audit());
        assertEquals(2, pruned.firings());
        assertEquals(2, pruned.transcripts());
    }

    @Test
    void fingerprintRoundTrips() {
        storage.saveBelief(0, 2.0d, 3.0d, 1L).join();
        storage.saveBelief(0, 4.0d, 3.0d, 2L).join();
        assertEquals(4.0d, storage.loadBeliefs().join().get(0).alpha());

        storage.addExemption("a", "b", "mod", 1L).join();
        assertEquals(1, storage.loadExemptions(10).join().size());
        assertEquals(1, storage.removeExemption("a", "b").join().intValue());

        storage.openSessionInterval("u", "203.0.113.7", 1L).join();
        assertEquals(1, storage.closeSessionIntervals("u", 2L).join().intValue());
        assertEquals(2L, storage.listSessionIntervals("u", 10).join().get(0).logoutAt());

        storage.recordActivityHour("u", 5).join();
        storage.recordActivityHour("u", 5).join();
        assertEquals(2L, storage.hourHistogram("u").join()[5]);

        storage.recordAddress("u", "203.0.113.7", 1L).join();
        storage.recordAddress("u", "203.0.113.7", 2L).join();
        final AddressRow address = storage.listAddresses("u", 10).join().get(0);
        assertEquals(1L, address.firstSeen());
        assertEquals(2L, address.lastSeen());
        assertEquals(2L, address.hits());

        final long id = sanction("u", "SUSPENSION");
        storage.persistSignals(id, new int[]{0}, new String[]{"203.0.113.7"}, new double[]{0.5d}).join();
        storage.refreshFrequencyAggregate().join();
        assertEquals(1, storage.loadFrequencies(10).join().size());
        assertEquals(1L, storage.corpusSize().join().longValue());
        assertEquals(1, storage.listSignals(id).join().size());
        assertEquals(List.of("203.0.113.7"), storage.distinctSignalValues(0, 10, 0).join());
        assertEquals(List.of("u"), storage.accountsForSignalValue(0, "203.0.113.7").join());
        assertEquals(1, storage.sanctionsForSignalValue(0, "203.0.113.7", 10, 0).join().size());
        assertEquals(1, storage.listSignalLinks(10).join().size());
        assertTrue(storage.coincidentAccounts("u").join().isEmpty());
    }

    @Test
    void removalAndReinstatementFollowTheGuards() {
        final long id = sanction("u", "SUSPENSION");
        assertEquals(1, storage.liftSanction(id, "mod", 2_000L, "reason", 1, 0L).join().intValue());
        assertEquals(0, storage.liftSanction(id, "mod", 2_000L, "reason", 1, 0L).join().intValue());
        // A pardoned sanction stays in precedent.
        assertEquals(1, storage.precedent("u", "P.2.1", 3_000L).join().priorSanctions());

        assertEquals(1, storage.unliftSanction(id, "mod", 3_000L, null).join().intValue());
        assertEquals(1, storage.findSanction(id).join().active());

        assertEquals(1, storage.countLiftable(Storage.BulkCriterion.RULE, "P.2.1").join().intValue());
        assertEquals(1, storage.bulkLift(Storage.BulkCriterion.RULE, "P.2.1", "mod", 4_000L, null).join().intValue());
        // A vacated sanction leaves precedent.
        assertEquals(0, storage.precedent("u", "P.2.1", 5_000L).join().priorSanctions());
        assertEquals(3, storage.listAudit(id, 10, 0).join().size() + storage.listAuditByAction("BULK_LIFT", 10, 0).join().size());
    }

    @Test
    void sweepDeactivatesAnExpiredSanction() {
        final long id = storage.persistSanction(
                SanctionRows.of("u", "MUTE").expiresAt(1_500L).build(), List.of()).join();
        assertEquals(1, storage.deactivateExpired(2_000L).join().expired());
        assertEquals(0, storage.findSanction(id).join().active());
        assertEquals(0, storage.deactivateExpired(2_000L).join().expired());
    }
}