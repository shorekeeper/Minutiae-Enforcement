package org.synergyst.minutiae.execute;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.chat.ChatCaptureConfig;
import org.synergyst.minutiae.chat.ChatHistoryService;
import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.fingerprint.FingerprintConfig;
import org.synergyst.minutiae.fingerprint.FingerprintService;
import org.synergyst.minutiae.fingerprint.SessionRegistry;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.net.ServerIdentity;
import org.synergyst.minutiae.resolve.ResolvedSanction;
import org.synergyst.minutiae.storage.EvidenceRow;
import org.synergyst.minutiae.storage.Precedent;
import org.synergyst.minutiae.storage.SanctionState;
import org.synergyst.minutiae.storage.SanctionTraceRow;
import org.synergyst.minutiae.storage.SanctionView;
import org.synergyst.minutiae.storage.sql.SqlStorage;
import org.synergyst.minutiae.storage.sql.SqliteDialect;
import org.synergyst.minutiae.time.DurationSpec;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Persists drafts through the recorder on a file-backed SQLite database and reads the record back through the storage facade. Fingerprint capture is disabled and no chat line is retained, so signals and the transcript stay empty.
 */
final class SanctionRecorderTest {

    private static final long DAY = 86_400_000L;
    private static final TargetRef BOB =
            new TargetRef(UUID.fromString("00000000-0000-0000-0000-000000000009"), "Bob");

    @TempDir
    Path dir;

    private AsyncScheduler scheduler;
    private SqlStorage storage;
    private SanctionRecorder recorder;

    @BeforeEach
    void boot() {
        final KernelLogger log = new KernelLogger(LoggerFactory.getLogger("test"), System.nanoTime(), false);
        scheduler = new AsyncScheduler(log);
        final StorageConfig config = new StorageConfig("SQLITE", "test.db", "127.0.0.1", 3306,
                "minutiae", "minutiae", "", "", 2, 5_000L, 5_000L, false);
        storage = new SqlStorage(log, config, new SqliteDialect(), scheduler, dir);
        storage.boot();
        // A disabled capture touches neither the engine nor the plugin, so both are absent.
        final FingerprintService fingerprint = new FingerprintService(log, storage, new SessionRegistry(),
                new FingerprintConfig(false, new double[0], 1_000L), null, null, null);
        final ChatHistoryService chat = new ChatHistoryService(log, storage, ChatCaptureConfig.from(null));
        recorder = new SanctionRecorder(storage, fingerprint, chat, new ServerIdentity("srv-test"));
    }

    @AfterEach
    void close() {
        storage.shutdown();
        scheduler.shutdown();
    }

    private static DurationSpec d(final String raw) {
        return DurationSpec.parse(raw);
    }

    private static ResolvedSanction sanction(final Measure measure, final DurationSpec duration, final List<String> counts,
                                             final ResolvedSanction.Windows windows,
                                             final ResolvedSanction.Attribution attribution,
                                             final ResolvedSanction.Flags flags) {
        return new ResolvedSanction("Bob", "griefing", measure, "P.3.2", counts, "reason", duration, true, List.of(),
                0L, Map.of(), 0, 0L, 0L, windows, attribution, flags);
    }

    private static ExecutionOutcome outcome(final Measure measure, final DurationSpec duration, final long expiresAt,
                                            final boolean stayed, final boolean unsigned) {
        return new ExecutionOutcome(-1L, measure, duration, expiresAt, 0L, 0L, 1, false, 0, 0, stayed, false,
                unsigned, false, 1, 0);
    }

    private static SanctionRecorder.Draft draft(final ResolvedSanction r, final ExecutionOutcome o, final long cosignUntil) {
        final long finalMs = o.finalDuration().permanent() ? -1L : o.finalDuration().millis();
        return new SanctionRecorder.Draft(r, BOB, o, new DurationCalculator.Term(o.finalDuration(), false, -1, finalMs),
                new Precedent(1, 2, true), "SYSTEM", "Archevod", "moderator", 1_000L, cosignUntil, 1_000L);
    }

    @Test
    void recordCarriesItsAttachmentsAndTheSignatureDemand() {
        final ResolvedSanction r = sanction(Measure.SUSPENSION, d("2d"), List.of("P.1.1"), ResolvedSanction.Windows.NONE,
                new ResolvedSanction.Attribution("SYSTEM", null, "internal", List.of(), "ground",
                        new ResolvedSanction.Exhibit("https://example.org/a", "video", false)),
                ResolvedSanction.Flags.DEFAULT);
        final long id = recorder.persist(draft(r, outcome(Measure.SUSPENSION, d("2d"), 1_000L + 2L * DAY, false, true), 9_000L)).join();

        final SanctionView view = storage.findSanction(id).join();
        assertEquals("SYSTEM", view.staff());
        assertEquals("Archevod", view.issuer());
        assertEquals("griefing", view.layout());
        assertEquals(1_000L + 2L * DAY, view.expiresAt());
        assertEquals(0, view.active());
        assertEquals(SanctionState.UNSIGNED, SanctionState.of(view, 2_000L));
        assertEquals(List.of("P.1.1"), storage.listProvisions(id).join());

        final List<EvidenceRow> evidence = storage.listEvidence(id).join();
        assertEquals(1, evidence.size());
        assertEquals("https://example.org/a", evidence.get(0).url());
        assertEquals("video", evidence.get(0).type());
        // The record names the issuing sender, not the attributed staff name.
        assertEquals("Archevod", evidence.get(0).addedBy());
        assertEquals("moderator", evidence.get(0).addedRank());

        final SanctionTraceRow trace = storage.findTrace(id).join();
        assertEquals(1, trace.priorSanctions());
        assertEquals(2, trace.priorWarnings());
        assertTrue(trace.inProbation());
        assertEquals("ground", trace.departure());
        assertEquals(2L * DAY, trace.finalMs());

        assertTrue(storage.listSignals(id).join().isEmpty());
        assertTrue(storage.listTranscript(id).join().isEmpty());
    }

    @Test
    void plainSanctionIsRecordedInForce() {
        final ResolvedSanction r = sanction(Measure.MUTE, d("1h"), List.of(), ResolvedSanction.Windows.NONE,
                ResolvedSanction.Attribution.NONE, ResolvedSanction.Flags.DEFAULT);
        final long id = recorder.persist(draft(r, outcome(Measure.MUTE, d("1h"), 3_601_000L, false, false), 0L)).join();
        assertEquals(1, storage.findSanction(id).join().active());
        assertTrue(storage.listEvidence(id).join().isEmpty());
    }

    @Test
    void stayRunsFromTheMomentOfIssuance() {
        final ResolvedSanction r = sanction(Measure.MUTE, d("1h"), List.of(),
                new ResolvedSanction.Windows(d("1h"), null, null, null, null, null, null, null),
                ResolvedSanction.Attribution.NONE, ResolvedSanction.Flags.DEFAULT);
        final long id = recorder.persist(draft(r, outcome(Measure.MUTE, d("1h"), 3_601_000L, true, false), 0L)).join();

        final SanctionView view = storage.findSanction(id).join();
        assertEquals(1, view.stayed());
        assertEquals(0, view.active());
        // The stay deadline lies an hour past the issuance, so the stay is still open to activation.
        assertEquals(1, storage.activateStays(BOB.uuid().toString(), 2_000L).join().intValue());
    }

    @Test
    void provisionalHoldIsMarkedForReviewAtItsExpiry() {
        final ResolvedSanction r = sanction(Measure.QUARANTINE, d("4s"), List.of(), ResolvedSanction.Windows.NONE,
                ResolvedSanction.Attribution.NONE, new ResolvedSanction.Flags(false, true, true, false, false, false));
        final long id = recorder.persist(draft(r, outcome(Measure.QUARANTINE, d("4s"), 5_000L, false, false), 0L)).join();

        assertTrue(storage.claimReviewDue(4_999L, 10).join().isEmpty());
        final List<SanctionView> due = storage.claimReviewDue(5_000L, 10).join();
        assertEquals(1, due.size());
        assertEquals(id, due.get(0).id());
    }
}