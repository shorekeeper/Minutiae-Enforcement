package org.synergyst.minutiae.storage.sql;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.AmendResult;
import org.synergyst.minutiae.storage.SanctionRow;
import org.synergyst.minutiae.storage.SanctionRows;
import org.synergyst.minutiae.storage.SanctionTraceRow;
import org.synergyst.minutiae.storage.SanctionView;
import org.synergyst.minutiae.storage.Storage;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Exercises the storage side of term assignment: the lookup behind the repeat refusal, the term an appended one follows, the move of waiting terms when the one ahead ends early, and the credit an amendment records.
 */
final class TermAssignmentStoreTest {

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
    void recentSanctionUnderTheRuleIsFoundUntilItIsLifted() {
        final long id = persist(SanctionRows.of("u", "MUTE").build());
        assertEquals(id, storage.recentUnderRule("u", "P.2.1", 500L).join().longValue());
        // The bound is exclusive: the factory issues at 1000.
        assertEquals(0L, storage.recentUnderRule("u", "P.2.1", 1_000L).join().longValue());
        assertEquals(0L, storage.recentUnderRule("u", "P.3.2", 500L).join().longValue());
        assertEquals(0L, storage.recentUnderRule("other", "P.2.1", 500L).join().longValue());

        storage.liftSanction(id, "mod", 2_000L, null, 0, 0L).join();
        assertEquals(0L, storage.recentUnderRule("u", "P.2.1", 500L).join().longValue());
    }

    @Test
    void latestExpiryIgnoresOtherMeasuresAndTermsWithoutAnEnd() {
        persist(SanctionRows.of("u", "MUTE").expiresAt(5_000L).build());
        persist(SanctionRows.of("u", "MUTE").expiresAt(8_000L).build());
        persist(SanctionRows.of("u", "MUTE").build());
        persist(SanctionRows.of("u", "QUARANTINE").expiresAt(20_000L).build());

        assertEquals(8_000L, storage.latestExpiry("u", "MUTE", 2_000L).join().longValue());
        assertEquals(0L, storage.latestExpiry("u", "MUTE", 9_000L).join().longValue());
        assertEquals(0L, storage.latestExpiry("u", "SUSPENSION", 2_000L).join().longValue());
    }

    @Test
    void removalAdvancesTheTermsThatFollow() {
        final long first = persist(SanctionRows.of("u", "MUTE").expiresAt(10_000L).build());
        final long second = persist(SanctionRows.of("u", "MUTE").startsAt(10_000L).expiresAt(15_000L).build());
        final long third = persist(SanctionRows.of("u", "MUTE").startsAt(15_000L).expiresAt(18_000L).build());
        final long other = persist(SanctionRows.of("u", "QUARANTINE").startsAt(10_000L).expiresAt(15_000L).build());

        storage.liftSanction(first, "mod", 4_000L, null, 0, 0L).join();

        final SanctionView moved = storage.findSanction(second).join();
        assertEquals(4_000L, moved.startsAt());
        assertEquals(9_000L, moved.expiresAt());
        final SanctionView chained = storage.findSanction(third).join();
        assertEquals(9_000L, chained.startsAt());
        assertEquals(12_000L, chained.expiresAt());
        // A term of another measure waited for something else and is left alone.
        assertEquals(10_000L, storage.findSanction(other).join().startsAt());
    }

    @Test
    void waitingTermStopsAtATermStillRunning() {
        persist(SanctionRows.of("u", "MUTE").expiresAt(6_000L).build());
        final long longer = persist(SanctionRows.of("u", "MUTE").expiresAt(10_000L).build());
        final long waiting = persist(SanctionRows.of("u", "MUTE").startsAt(10_000L).expiresAt(13_000L).build());

        storage.liftSanction(longer, "mod", 4_000L, null, 0, 0L).join();

        final SanctionView moved = storage.findSanction(waiting).join();
        assertEquals(6_000L, moved.startsAt());
        assertEquals(9_000L, moved.expiresAt());
    }

    @Test
    void bulkRemovalAdvancesTheTermsThatFollow() {
        persist(SanctionRows.of("u", "MUTE").rule("P.1.1").expiresAt(10_000L).build());
        final long waiting = persist(SanctionRows.of("u", "MUTE").startsAt(10_000L).expiresAt(12_000L).build());

        storage.bulkLift(Storage.BulkCriterion.RULE, "P.1.1", "mod", 3_000L, null).join();

        assertEquals(3_000L, storage.findSanction(waiting).join().startsAt());
        assertEquals(5_000L, storage.findSanction(waiting).join().expiresAt());
    }

    @Test
    void amendmentCreditsTimeSpentAndTheTraceKeepsTheGround() {
        final long id = persist(SanctionRows.of("u", "MUTE").expiresAt(10_000L).build());
        storage.persistTrace(new SanctionTraceRow(id, 0, 0, false, false, -1, 9_000L, 9_000L, false, "ground", 0L)).join();

        final AmendResult result = storage.amendSanction(id, null, null, 20_000L, List.of(), "mod", 4_000L).join();
        assertEquals(3_000L, result.changes().creditedMs());

        final SanctionTraceRow trace = storage.findTrace(id).join();
        assertEquals("ground", trace.departure());
        assertEquals(3_000L, trace.creditedMs());

        // An amendment that leaves the term alone credits nothing and keeps the recorded amount.
        assertEquals(0L, storage.amendSanction(id, null, "other", null, List.of(), "mod", 5_000L).join()
                .changes().creditedMs());
        assertEquals(3_000L, storage.findTrace(id).join().creditedMs());
    }

    @Test
    void traceWithoutAGroundReadsAsNull() {
        final long id = persist(SanctionRows.of("u", "MUTE").build());
        storage.persistTrace(new SanctionTraceRow(id, 0, 0, false, false, -1, 0L, 0L, false, null, 0L)).join();
        assertNull(storage.findTrace(id).join().departure());
    }

    @Test
    void banWithoutAnEndIsReportedBeforeADatedOne() {
        persist(SanctionRows.of("u", "SUSPENSION").expiresAt(50_000L).build());
        final long permanent = persist(SanctionRows.of("u", "CUSTODY").build());
        assertEquals(permanent, storage.activeConnectionBan("u", 2_000L).join().id());
    }
}