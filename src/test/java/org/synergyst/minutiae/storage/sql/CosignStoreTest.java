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
import org.synergyst.minutiae.storage.SanctionState;
import org.synergyst.minutiae.storage.SanctionView;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CosignStoreTest {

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

    private long unsigned(final String uuid) {
        return storage.persistSanction(SanctionRows.of(uuid, "CUSTODY").cosignUntil(10_000L).build(), List.of()).join();
    }

    @Test
    void unsignedSanctionImposesNothingAndCountsTowardNothing() {
        final long id = unsigned("u");
        final SanctionView view = storage.findSanction(id).join();
        assertEquals(SanctionState.UNSIGNED, SanctionState.of(view, 2_000L));
        assertEquals(10_000L, view.cosignUntil());
        assertNull(storage.activeConnectionBan("u", 2_000L).join());
        assertEquals(0, storage.precedent("u", "P.2.1", 2_000L).join().priorSanctions());
        // It still stands in the way of a duplicate while it awaits its signature.
        assertEquals(id, storage.recentUnderRule("u", "P.2.1", 500L).join().longValue());
    }

    @Test
    void signatureOfAnotherSenderBringsTheSanctionIntoForce() {
        final long id = unsigned("u");
        // The factory issues as "mod": the issuer is refused by the update itself.
        assertEquals(0, storage.cosignSanction(id, "mod", 2_000L).join().intValue());
        assertEquals(1, storage.cosignSanction(id, "admin", 2_000L).join().intValue());
        assertEquals(0, storage.cosignSanction(id, "other", 2_500L).join().intValue());

        final SanctionView view = storage.findSanction(id).join();
        assertEquals(SanctionState.ACTIVE, SanctionState.of(view, 3_000L));
        assertEquals("admin", view.cosignBy());
        assertNotNull(storage.activeConnectionBan("u", 3_000L).join());
        assertEquals(1, storage.precedent("u", "P.2.1", 3_000L).join().priorSanctions());
        assertEquals("issued by mod", storage.listAuditByAction("COSIGN", 10, 0).join().get(0).detail());
    }

    @Test
    void passedDeadlineAdmitsNoSignatureAndThePollerVacates() {
        final long id = unsigned("u");
        assertEquals(0, storage.cosignSanction(id, "admin", 10_000L).join().intValue());
        assertTrue(storage.claimUnsigned(9_999L, "SYSTEM", 10).join().isEmpty());

        final List<SanctionView> lapsed = storage.claimUnsigned(10_000L, "SYSTEM", 10).join();
        assertEquals(1, lapsed.size());
        assertEquals(id, lapsed.get(0).id());
        assertTrue(storage.claimUnsigned(11_000L, "SYSTEM", 10).join().isEmpty());

        final SanctionView view = storage.findSanction(id).join();
        assertEquals(SanctionState.LIFTED, SanctionState.of(view, 11_000L));
        assertEquals("SYSTEM", view.liftedBy());
        assertEquals(0, storage.precedent("u", "P.2.1", 11_000L).join().priorSanctions());
        assertEquals(0L, storage.recentUnderRule("u", "P.2.1", 500L).join().longValue());
        assertEquals(1, storage.listAuditByAction("COSIGN_LAPSE", 10, 0).join().size());
    }

    @Test
    void reinstatementDoesNotBringAnUnsignedSanctionIntoForce() {
        final long id = unsigned("u");
        storage.claimUnsigned(10_000L, "SYSTEM", 10).join();
        assertEquals(1, storage.unliftSanction(id, "admin", 11_000L, null).join().intValue());

        final SanctionView view = storage.findSanction(id).join();
        assertEquals(0, view.active());
        assertEquals(SanctionState.UNSIGNED, SanctionState.of(view, 11_000L));
        assertNull(storage.activeConnectionBan("u", 11_000L).join());
    }

    @Test
    void sanctionWithoutTheDemandIsNeverClaimed() {
        final long id = storage.persistSanction(SanctionRows.of("u", "CUSTODY").build(), List.of()).join();
        assertTrue(storage.claimUnsigned(50_000L, "SYSTEM", 10).join().isEmpty());
        assertEquals(0, storage.cosignSanction(id, "admin", 2_000L).join().intValue());
        assertEquals(1, storage.findSanction(id).join().active());
    }
}