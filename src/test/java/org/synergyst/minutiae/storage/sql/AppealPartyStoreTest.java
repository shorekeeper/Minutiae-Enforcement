package org.synergyst.minutiae.storage.sql;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.AppealFiling;
import org.synergyst.minutiae.storage.AppealGround;
import org.synergyst.minutiae.storage.AppealView;
import org.synergyst.minutiae.storage.FilingResult;
import org.synergyst.minutiae.storage.PartyRole;
import org.synergyst.minutiae.storage.PartyRow;
import org.synergyst.minutiae.storage.SanctionRows;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the filing of claims: one pending case per sanction, the parties that enter it, the closing of claims by a verdict, and the round a confirmed hold starts.
 */
final class AppealPartyStoreTest {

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

    private long sanction() {
        return storage.persistSanction(SanctionRows.of("u", "MUTE").build(), List.of()).join();
    }

    private FilingResult file(final long ban, final String uuid, final String name, final PartyRole role,
                              final AppealGround ground, final long ts) {
        return storage.fileAppeal(new AppealFiling(ban, uuid, name, role, ground, "claim of " + name, ts)).join();
    }

    @Test
    void subjectOpensTheCaseAndStaffEntersIt() {
        final long ban = sanction();
        final FilingResult opened = file(ban, "u", "Bob", PartyRole.SUBJECT, AppealGround.MERITS, 2_000L);
        assertEquals(FilingResult.Outcome.OPENED, opened.outcome());
        assertEquals(opened.appealId(), storage.pendingAppeal(ban).join().longValue());

        // The subject is a party already, whatever ground the second claim names.
        assertEquals(FilingResult.Outcome.DUPLICATE,
                file(ban, "u", "Bob", PartyRole.SUBJECT, AppealGround.ULTRA_VIRES, 2_100L).outcome());

        final FilingResult joined = file(ban, "", "Eve", PartyRole.STAFF, AppealGround.MERITS, 2_200L);
        assertEquals(FilingResult.Outcome.JOINED, joined.outcome());
        assertEquals(opened.appealId(), joined.appealId());
        // A party without an account is recognised by name, without regard to case.
        assertEquals(FilingResult.Outcome.DUPLICATE,
                file(ban, "", "eve", PartyRole.STAFF, AppealGround.MERITS, 2_300L).outcome());

        final List<PartyRow> parties = storage.listParties(opened.appealId()).join();
        assertEquals(2, parties.size());
        assertEquals("SUBJECT", parties.get(0).role());
        assertEquals("u", parties.get(0).uuid());
        assertEquals("OPEN", parties.get(0).claim());
        assertEquals("claim of Bob", parties.get(0).text());
        assertEquals("STAFF", parties.get(1).role());
        assertEquals("Eve", parties.get(1).name());

        final AppealView view = storage.findAppeal(opened.appealId()).join();
        assertEquals("Bob", view.appellant());
        assertEquals("MERITS", view.ground());
        assertEquals("ISSUANCE", view.action());
        assertTrue(view.subjectFiled());
    }

    @Test
    void caseOpenedByStaffIsNoFilingOfTheSubjectUntilTheSubjectEnters() {
        final long ban = sanction();
        final FilingResult opened = file(ban, "", "Eve", PartyRole.STAFF, AppealGround.ULTRA_VIRES, 2_000L);
        assertEquals("ULTRA_VIRES", storage.findAppeal(opened.appealId()).join().ground());
        assertFalse(storage.findAppeal(opened.appealId()).join().subjectFiled());
        assertFalse(storage.appealRound(ban).join().get(0).subjectFiled());

        assertEquals(FilingResult.Outcome.JOINED,
                file(ban, "u", "Bob", PartyRole.SUBJECT, AppealGround.MERITS, 2_100L).outcome());
        assertTrue(storage.findAppeal(opened.appealId()).join().subjectFiled());
        // The case keeps the ground it was opened on; the ground of each claim is with its party.
        assertEquals("ULTRA_VIRES", storage.findAppeal(opened.appealId()).join().ground());
        assertEquals("MERITS", storage.listParties(opened.appealId()).join().get(1).ground());
    }

    @Test
    void verdictClosesTheClaimsAndFreesTheSanctionForANewCase() {
        final long ban = sanction();
        final long first = file(ban, "u", "Bob", PartyRole.SUBJECT, AppealGround.MERITS, 2_000L).appealId();
        file(ban, "", "Eve", PartyRole.STAFF, AppealGround.MERITS, 2_100L);

        assertEquals(1, storage.decideAppeal(first, "DENIED", null, "Rev", 3_000L).join().intValue());
        assertEquals(0, storage.decideAppeal(first, "ACCEPTED", null, "Other", 3_100L).join().intValue());
        for (final PartyRow party : storage.listParties(first).join()) {
            assertEquals("CLOSED", party.claim());
        }
        assertEquals(0L, storage.pendingAppeal(ban).join().longValue());

        final FilingResult second = file(ban, "u", "Bob", PartyRole.SUBJECT, AppealGround.MERITS, 4_000L);
        assertEquals(FilingResult.Outcome.OPENED, second.outcome());
        assertEquals(2, storage.appealRound(ban).join().size());
    }

    @Test
    void confirmationOfAHoldStartsANewRoundAndKeepsTheAppealability() {
        final long ban = storage.persistSanction(
                SanctionRows.of("u", "QUARANTINE").provisional().build(), List.of()).join();
        assertEquals(1, storage.findSanction(ban).join().provisional());
        final long first = file(ban, "u", "Bob", PartyRole.SUBJECT, AppealGround.ULTRA_VIRES, 2_000L).appealId();
        storage.decideAppeal(first, "DENIED", null, "Rev", 2_500L).join();
        storage.closeAppeals(ban, "Rev", 2_600L, "limit").join();
        assertEquals(1, storage.appealRound(ban).join().size());

        storage.amendSanction(ban, null, null, null, List.of(), "mod", 3_000L).join();
        assertEquals(0, storage.findSanction(ban).join().provisional());
        assertTrue(storage.appealRound(ban).join().isEmpty());
        // The confirmation restarts the count and nothing else: a sanction closed to appeal stays closed.
        assertEquals(0, storage.findSanction(ban).join().appealable());
    }
}