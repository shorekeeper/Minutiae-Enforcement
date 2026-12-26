package org.synergyst.minutiae.execute;

import org.synergyst.minutiae.annotation.RawAnnotation;
import org.synergyst.minutiae.chat.ChatHistoryService;
import org.synergyst.minutiae.chat.ChatSnapshot;
import org.synergyst.minutiae.fingerprint.CaptureArrays;
import org.synergyst.minutiae.fingerprint.FingerprintService;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.net.ServerIdentity;
import org.synergyst.minutiae.resolve.ResolvedSanction;
import org.synergyst.minutiae.storage.Precedent;
import org.synergyst.minutiae.storage.SanctionRow;
import org.synergyst.minutiae.storage.SanctionTraceRow;
import org.synergyst.minutiae.storage.Storage;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Assembles and persists the record of an issued sanction: the sanction row and everything stored beside it.
 *
 * <p>The row carries the identifier of the issuing instance and the deadlines derived from the windows of the resolved sanction. Beside it the recorder stores, in this order, the fingerprint signals of the subject, the internal case note, the evidence stated with the sanction, the chat transcript, and the decision trace. The order is fixed so that the trace, written last, is present only for a record whose attachments were all stored.
 *
 * <p>Persisted fields keep canonical raw forms: a stored string cannot be re-localised per viewer. The recorder decides nothing about the sanction; the term, the effective measure, and the signature deadline are computed by its caller and arrive in the {@link Draft}.
 *
 * <p>The transcript is snapshotted on the calling thread, before the first storage stage, so it holds the lines that preceded the issuance. Signals are captured once the row is stored, on the thread that completes that stage; the capture may perform a bounded reverse-DNS lookup, so {@link #persist} must not be invoked on the server main thread. The recorder holds no mutable state and is safe for concurrent use.
 */
public final class SanctionRecorder {

    /**
     * Everything the record of one issuance is assembled from.
     *
     * @param sanction    the resolved sanction
     * @param target      the resolved target
     * @param outcome     the computed outcome, carrying no identifier yet
     * @param term        the computed term, whose decision inputs go into the trace
     * @param precedent   the consulted precedent
     * @param staff       the attributed staff name
     * @param issuedBy    name of the sender that issued the sanction; it is also the author of the stated evidence
     * @param rankId      rank identifier of the issuing sender, kept with the evidence record
     * @param issuedAt    the issue timestamp in epoch milliseconds, possibly backdated
     * @param cosignUntil deadline of the demanded second signature in epoch milliseconds, or zero when none is demanded
     * @param now         the moment of issuance in epoch milliseconds
     */
    public record Draft(ResolvedSanction sanction, TargetRef target, ExecutionOutcome outcome,
                        DurationCalculator.Term term, Precedent precedent, String staff, String issuedBy,
                        String rankId, long issuedAt, long cosignUntil, long now) {

        public Draft {
            Objects.requireNonNull(sanction, "sanction");
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(term, "term");
            Objects.requireNonNull(precedent, "precedent");
            Objects.requireNonNull(staff, "staff");
            Objects.requireNonNull(issuedBy, "issuedBy");
        }
    }

    private final Storage storage;
    private final FingerprintService fingerprint;
    private final ChatHistoryService chatHistory;
    private final ServerIdentity identity;

    /**
     * Creates the recorder.
     *
     * @param storage     persistence backend
     * @param fingerprint fingerprint capture for connection-blocking sanctions
     * @param chatHistory chat transcript capture
     * @param identity    identity of this instance, recorded on every row
     */
    public SanctionRecorder(final Storage storage, final FingerprintService fingerprint,
                            final ChatHistoryService chatHistory, final ServerIdentity identity) {
        this.storage = Objects.requireNonNull(storage, "storage");
        this.fingerprint = Objects.requireNonNull(fingerprint, "fingerprint");
        this.chatHistory = Objects.requireNonNull(chatHistory, "chatHistory");
        this.identity = Objects.requireNonNull(identity, "identity");
    }

    /**
     * Persists the record of an issuance.
     *
     * @param d the draft
     * @return a stage yielding the generated sanction identifier once the row and every attachment are stored
     */
    public CompletableFuture<Long> persist(final Draft d) {
        final ResolvedSanction r = d.sanction();
        final ExecutionOutcome o = d.outcome();
        final UUID uuid = d.target().uuid();
        final Measure measure = o.effectiveMeasure();

        final boolean wanted = chatHistory.shouldCapture(
                r.explicit().containsKey("transcript"),
                measure.blocksConnection() || o.behaviourMask() != 0L);
        final ChatSnapshot transcript = wanted ? chatHistory.snapshot(uuid) : ChatSnapshot.EMPTY;

        return storage.persistSanction(rowOf(d), r.counts()).thenCompose(id -> signals(id, uuid, measure)
                .thenCompose(ignored -> note(id, d))
                .thenCompose(ignored -> exhibit(id, d))
                .thenCompose(ignored -> chatHistory.persist(id, transcript))
                .thenCompose(ignored -> storage.persistTrace(traceOf(id, d)))
                .thenApply(ignored -> id));
    }

    private SanctionRow rowOf(final Draft d) {
        final ResolvedSanction r = d.sanction();
        final ExecutionOutcome o = d.outcome();
        final ResolvedSanction.Windows w = r.windows();
        final ResolvedSanction.Flags flags = r.flags();
        final Measure measure = o.effectiveMeasure();
        final long issuedAt = d.issuedAt();

        // A stay runs from the moment of issuance; every other window runs from the issue time, which a backdate moves into the past.
        final long stayUntil = o.stayed() ? d.now() + w.stay().millis() : 0L;
        final long suspendUntil = o.suspended() ? issuedAt + w.suspend().millis() : 0L;
        final long decayAt = w.decay() != null ? issuedAt + w.decay().millis() : 0L;
        final long probationUntil = w.probation() != null ? issuedAt + w.probation().millis() : 0L;
        final long expungeAt = w.expunge() != null ? issuedAt + w.expunge().millis() : 0L;
        // A provisional hold without a review of its own is marked for review at its expiry, so staff are told when a hold lapses unconfirmed.
        final long reviewAt = w.review() != null ? issuedAt + w.review().millis()
                : flags.provisional() && o.expiresAt() != 0L ? o.expiresAt() : 0L;

        return new SanctionRow(
                d.target().uuid().toString(), d.target().name(), r.layoutKey(), r.rule(), r.reason(), measure.name(),
                issuedAt, o.expiresAt(), renderAnnotations(r), o.behaviourMask(), r.weaveParent(), identity.id(),
                new SanctionRow.Windows(stayUntil, decayAt, probationUntil, suspendUntil, reviewAt, expungeAt,
                        o.startsAt(), d.cosignUntil()),
                new SanctionRow.Attribution(d.staff(), d.issuedBy(), r.attribution().link()),
                // A sanction that awaits its second signature is recorded out of force, whatever else holds.
                new SanctionRow.Flags(d.cosignUntil() == 0L && inForce(measure, o.stayed(), o.suspended()),
                        o.stayed(), o.suspended(), flags.provisional(), flags.appealable()));
    }

    private static SanctionTraceRow traceOf(final long id, final Draft d) {
        return new SanctionTraceRow(id, d.precedent().priorSanctions(), d.precedent().priorWarnings(),
                d.precedent().inProbation(), d.term().escalated(), d.term().ladderIndex(), d.term().baseMs(),
                d.term().finalMs(), d.outcome().warned(), d.sanction().attribution().departure(), 0L);
    }

    /** Stores the signals of the subject. They are captured only for a measure that blocks connection: those are the sanctions a later login is scored against. */
    private CompletableFuture<Void> signals(final long id, final UUID uuid, final Measure measure) {
        if (!measure.blocksConnection()) {
            return CompletableFuture.completedFuture(null);
        }
        final CaptureArrays capture = fingerprint.capture(uuid);
        return capture.size() == 0
                ? CompletableFuture.completedFuture(null)
                : storage.persistSignals(id, capture.types(), capture.values(), capture.weights());
    }

    private CompletableFuture<Void> note(final long id, final Draft d) {
        final String note = d.sanction().attribution().note();
        if (note == null || note.isBlank()) {
            return CompletableFuture.completedFuture(null);
        }
        return storage.addCaseNote(id, d.target().uuid().toString(), d.staff(), note, d.now()).thenApply(ignored -> null);
    }

    /** Stores the evidence stated with the sanction, when any. The record names the sender that issued the sanction, not the attributed staff name. */
    private CompletableFuture<Void> exhibit(final long id, final Draft d) {
        final ResolvedSanction.Exhibit exhibit = d.sanction().attribution().exhibit();
        if (exhibit.url() == null) {
            return CompletableFuture.completedFuture(null);
        }
        return storage.addEvidence(id, exhibit.url(), exhibit.type(), d.issuedBy(), d.rankId(), d.now())
                .thenApply(ignored -> null);
    }

    /** Reports whether a sanction is recorded as in force: it is not deferred and its measure lasts beyond the instant of application. */
    private static boolean inForce(final Measure m, final boolean stayed, final boolean suspended) {
        return !stayed && !suspended && m.temporal() != Measure.Temporal.INSTANTANEOUS;
    }

    /** Renders the explicit annotations in their canonical token form for the persisted row. */
    private static String renderAnnotations(final ResolvedSanction r) {
        final StringBuilder sb = new StringBuilder(64);
        for (final RawAnnotation a : r.explicit().values()) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(a.toDisplay());
        }
        return sb.toString();
    }
}