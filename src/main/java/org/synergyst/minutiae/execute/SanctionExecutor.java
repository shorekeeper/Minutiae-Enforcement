package org.synergyst.minutiae.execute;

import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.message.Arg;
import org.synergyst.minutiae.message.MessageKey;
import org.synergyst.minutiae.resolve.ResolvedSanction;
import org.synergyst.minutiae.storage.Precedent;
import org.synergyst.minutiae.storage.Storage;
import org.synergyst.minutiae.time.DurationSpec;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Orchestrates the issuance and amendment of resolved sanctions.
 *
 * <p>An issuance resolves the target through {@link TargetResolver}, refuses a repeat of a recent sanction under the same rule, consults precedent (rule-scoped, or chain-scoped for a joinder), evaluates the warn-first gate, obtains the term from {@link DurationCalculator}, has {@link SanctionRecorder} persist the record with its signals, case note, evidence, transcript, and decision trace, activates lapsed stays and suspended sentences, and hands the persisted outcome to {@link MechanismApplier} and {@link IssuanceReporter}. An amendment mutates an existing record and reconciles its in-session effects. The executor owns the order of these steps and the decisions between them; each collaborator owns one concern and knows nothing of the others.
 *
 * <h2>Repeated sanctions</h2>
 * <p>A free-standing sanction is refused while an earlier, unlifted sanction of the same subject under the same primary rule was issued within the repeat window. A sanction joined under an existing case and an amendment are deliberate continuations and are not compared. The comparison and the insertion are separate storage operations, so two issuances racing within milliseconds can both pass; the refusal guards against two actors reacting to one act, not against a race.
 *
 * <h2>Appended terms</h2>
 * <p>A consecutive sanction is in force from issuance like any other; what moves is its end. Its term begins where the latest term of the same measure the subject is under ends, and that start is persisted so that an early end of the preceding term can move it.
 *
 * <h2>Threading</h2>
 * <p>Rank attribution is resolved on the calling thread, before any hand-off, because it inspects live permissions for player issuers. All persistence occurs on the asynchronous scheduler; mechanism, reporting, and observer callbacks are marshalled to the server main thread.
 *
 * <h2>Localisation</h2>
 * <p>Persisted fields retain canonical raw forms, since a stored string cannot be re-localised per viewer; every displayed form is produced by the collaborators per recipient.
 */
public final class SanctionExecutor {

    /** One issuance attempt: what is issued, to whom, on whose behalf, and who learns the outcome. */
    private record Request(ResolvedSanction r, TargetRef target, CommandSender issuer, String staff, String rankId,
                           IssueObserver observer) {
    }

    private final KernelLogger log;
    private final Storage storage;
    private final TargetResolver targets;
    private final DurationCalculator calculator;
    private final MechanismApplier mechanism;
    private final IssuanceReporter reporter;
    private final SanctionRecorder recorder;
    private final LongSupplier repeatWindowMs;
    private final Supplier<CosignConfig> cosign;
    private final JavaPlugin plugin;

    /**
     * Creates the executor.
     *
     * @param log            diagnostic logger
     * @param storage        persistence backend, for the reads an issuance depends on, for activations, and for amendments
     * @param targets        target resolution
     * @param calculator     term computation
     * @param mechanism      enforcement mechanism
     * @param reporter       outcome reporting
     * @param recorder       assembly and persistence of the issued record
     * @param repeatWindowMs supplies the span within which a second sanction of one subject under one rule is refused, in milliseconds; zero for none
     * @param cosign         supplies the policy deciding which sanctions await a second signature
     * @param plugin         owning plugin, for main-thread scheduling
     */
    public SanctionExecutor(final KernelLogger log,
                            final Storage storage,
                            final TargetResolver targets,
                            final DurationCalculator calculator,
                            final MechanismApplier mechanism,
                            final IssuanceReporter reporter,
                            final SanctionRecorder recorder,
                            final LongSupplier repeatWindowMs,
                            final Supplier<CosignConfig> cosign,
                            final JavaPlugin plugin) {
        this.log = log;
        this.storage = storage;
        this.targets = targets;
        this.calculator = calculator;
        this.mechanism = mechanism;
        this.reporter = reporter;
        this.recorder = recorder;
        this.repeatWindowMs = repeatWindowMs;
        this.cosign = cosign;
        this.plugin = plugin;
    }

    /**
     * Receiver of the terminal outcome of one issuance attempt.
     *
     * <p>The executor knows nothing of what caused an issuance, so an originating subsystem supplies an observer to correlate the outcome with its own record. Exactly one method is invoked per attempt. Both are invoked on the server main thread.
     */
    public interface IssueObserver {

        /** The inert observer, used by callers with nothing to correlate. */
        IssueObserver NONE = new IssueObserver() {
            @Override
            public void onIssued(final long banId, final boolean dryRun) {
            }

            @Override
            public void onRejected(final String reason) {
            }
        };

        /**
         * A sanction was resolved and, unless dry-run, persisted and applied.
         *
         * @param banId  the persisted identifier, or {@code -1} for a dry run
         * @param dryRun whether the attempt applied no effect
         */
        void onIssued(long banId, boolean dryRun);

        /**
         * The attempt did not produce a sanction.
         *
         * @param reason a concise diagnostic
         */
        void onRejected(String reason);
    }

    /**
     * Executes a resolved sanction on behalf of an issuer.
     *
     * @param r      the resolved sanction
     * @param issuer the command sender
     */
    public void execute(final ResolvedSanction r, final CommandSender issuer) {
        execute(r, issuer, IssueObserver.NONE);
    }

    /**
     * Executes a resolved sanction on behalf of an issuer, reporting the terminal outcome to an observer.
     *
     * @param r        the resolved sanction
     * @param issuer   the command sender
     * @param observer receives the outcome
     */
    public void execute(final ResolvedSanction r, final CommandSender issuer, final IssueObserver observer) {
        if (r.amendId() != 0L) {
            amend(r, issuer);
            return;
        }
        // Rank attribution inspects live permissions and must be evaluated on the calling thread, before the asynchronous hand-off below.
        final String rankId = reporter.rankOf(issuer);
        final String staff = r.attribution().staff() != null ? r.attribution().staff() : issuer.getName();

        targets.resolve(r.target()).whenComplete((target, err) -> {
            if (err != null) {
                fail(issuer, observer, err);
                return;
            }
            if (target == null) {
                runMain(() -> {
                    reporter.reply(issuer, MessageKey.ERROR_UNKNOWN_TARGET, Arg.s("target", r.target()));
                    observer.onRejected("unknown target " + r.target());
                });
                return;
            }
            final Request q = new Request(r, target, issuer, staff, rankId, observer);
            if (r.weaveParent() == 0L) {
                dispatch(q);
                return;
            }
            storage.findSanction(r.weaveParent()).whenComplete((parent, perr) -> {
                if (perr != null) {
                    fail(issuer, observer, perr);
                    return;
                }
                if (parent == null) {
                    runMain(() -> {
                        reporter.reply(issuer, MessageKey.ERROR_WEAVE_PARENT_NOT_FOUND, Arg.n("id", r.weaveParent()));
                        observer.onRejected("weave parent #" + r.weaveParent() + " not found");
                    });
                    return;
                }
                dispatch(q);
            });
        });
    }

    // ----------------------------------------------------------------------
    // Amend
    // ----------------------------------------------------------------------

    private void amend(final ResolvedSanction r, final CommandSender issuer) {
        final long now = System.currentTimeMillis();
        storage.findSanction(r.amendId()).thenAccept(view -> {
            if (view == null) {
                runMain(() -> reporter.reply(issuer, MessageKey.LIFT_NOT_FOUND, Arg.n("id", r.amendId())));
                return;
            }
            // An amendment can cut a term to nothing, so it is closed to the subject for the same reason a lift is. The subject is identified by account; the console is exempt.
            if (SanctionLift.ownSanction(issuer, view, null)) {
                runMain(() -> reporter.reply(issuer, MessageKey.ERROR_OWN_SANCTION, Arg.n("id", r.amendId())));
                return;
            }
            // An amended term keeps the origin of the original one, so time already spent under the sanction counts toward the new term. For a term appended to another the origin is its recorded start, not the issue time.
            final Long newExpires;
            if (r.durationOverridden() && r.duration() != null) {
                newExpires = r.duration().permanent() ? 0L : view.termStart() + r.duration().millis();
            } else {
                newExpires = null;
            }
            final ResolvedSanction.Exhibit exhibit = r.attribution().exhibit();
            // An amendment that demands evidence without stating any is satisfied by a record already on file. The resolver performs no I/O, so the check is made here, before anything is changed.
            final CompletableFuture<Boolean> onFile = exhibit.due()
                    ? storage.listEvidence(r.amendId()).thenApply(rows -> !rows.isEmpty())
                    : CompletableFuture.completedFuture(Boolean.TRUE);
            // A sanction contested in a pending appeal is not amended: the appeal is decided over the record as it stood when it was filed. The console is exempt, and so is a provisional hold, whose confirmation is itself an amendment: the subject must not be able to block it by appealing. The check and the amendment are separate storage operations; an appeal filed between them is not caught.
            final CompletableFuture<Long> disputed =
                    issuer instanceof org.bukkit.command.ConsoleCommandSender || view.provisional() == 1
                            ? CompletableFuture.completedFuture(0L) : storage.pendingAppeal(r.amendId());
            disputed.thenCompose(pending -> {
                if (pending != 0L) {
                    final long appealId = pending;
                    runMain(() -> reporter.reply(issuer, MessageKey.ERROR_HOLD,
                            Arg.n("id", r.amendId()), Arg.n("appeal", appealId)));
                    return CompletableFuture.<Boolean>completedFuture(null);
                }
                return onFile;
            }).thenCompose(satisfied -> {
                // A null answer is the refusal already reported.
                if (satisfied == null) {
                    return CompletableFuture.<org.synergyst.minutiae.storage.AmendResult>completedFuture(null);
                }
                if (!satisfied) {
                    runMain(() -> reporter.reply(issuer, MessageKey.RESOLVE_EVIDENCE_REQUIRED));
                    return CompletableFuture.<org.synergyst.minutiae.storage.AmendResult>completedFuture(null);
                }
                return storage.amendSanction(r.amendId(), r.rule(), r.reason(), newExpires, r.counts(),
                        issuer.getName(), now);
            }).whenComplete((result, err) -> runMain(() -> {
                if (err != null) {
                    reporter.reply(issuer, MessageKey.ERROR_ENFORCE_FAILED, Arg.s("error", rootMessage(err)));
                    log.error("amend", err, "amend failed for sanction #%d", r.amendId());
                    return;
                }
                // A null result is the refusal already reported above.
                if (result == null) {
                    return;
                }
                if (!result.found()) {
                    reporter.reply(issuer, MessageKey.LIFT_NOT_FOUND, Arg.n("id", r.amendId()));
                    return;
                }
                mechanism.reconcile(result, now);
                reporter.amended(issuer, r.amendId(), result);
                log.info("amend", "#%d amended by %s: %s", r.amendId(), issuer.getName(), result.diff());
                if (exhibit.url() != null) {
                    attach(issuer, r.amendId(), exhibit, now);
                }
            }));
        }).exceptionally(err -> {
            runMain(() -> reporter.reply(issuer, MessageKey.ERROR_ENFORCE_FAILED, Arg.s("error", rootMessage(err))));
            return null;
        });
    }

    // ----------------------------------------------------------------------
    // Fresh issuance
    // ----------------------------------------------------------------------

    /** Reads what the issuance depends on (a recent sanction under the rule, precedent, the term to follow) and issues when nothing refuses it. */
    private void dispatch(final Request q) {
        final ResolvedSanction r = q.r();
        final String uuid = q.target().uuid().toString();
        final long now = System.currentTimeMillis();

        // A joined sanction is a deliberate addition to an existing case, so only a free-standing one is compared against recent sanctions under its rule.
        final long window = repeatWindowMs.getAsLong();
        final boolean guarded = window > 0L && r.rule() != null && r.weaveParent() == 0L;
        final CompletableFuture<Long> conflict = guarded
                ? storage.recentUnderRule(uuid, r.rule(), now - window)
                : CompletableFuture.completedFuture(0L);

        conflict.thenCompose(conflictId -> {
            if (conflictId != 0L) {
                final long earlier = conflictId;
                // The refusal is reported for a dry run as well, so a preview never promises a sanction the live command would not issue.
                runMain(() -> {
                    reporter.reply(q.issuer(), MessageKey.ERROR_DOUBLE_JEOPARDY,
                            Arg.n("id", earlier), Arg.s("rule", r.rule()));
                    q.observer().onRejected("sanction #" + earlier + " under " + r.rule() + " lies within the repeat window");
                });
                return CompletableFuture.<Void>completedFuture(null);
            }
            final CompletableFuture<Precedent> precedent = r.weaveParent() != 0L
                    ? storage.chainPrecedent(r.weaveParent(), now)
                    : storage.precedent(uuid, r.rule(), now);
            return precedent.thenCompose(found -> {
                final boolean warned = warnGate(r, found);
                final Measure measure = warned ? Measure.WARN : r.measure();
                // Only a temporal term can be appended; an offence downgraded to a warning has no term at all.
                final boolean appended = r.flags().consecutive() && measure.temporal() == Measure.Temporal.TEMPORAL;
                final CompletableFuture<Long> preceding = appended
                        ? storage.latestExpiry(uuid, measure.name(), now)
                        : CompletableFuture.completedFuture(0L);
                return preceding.thenAccept(until -> issue(q, found, warned, measure, until, now));
            });
        }).exceptionally(err -> {
            fail(q.issuer(), q.observer(), err);
            return null;
        });
    }

    private void issue(final Request q, final Precedent precedent, final boolean warned, final Measure measure,
                       final long precedingUntil, final long now) {
        final ResolvedSanction r = q.r();
        final TargetRef target = q.target();
        final CommandSender issuer = q.issuer();
        final String staff = q.staff();
        final IssueObserver observer = q.observer();
        final UUID uuid = target.uuid();
        final ResolvedSanction.Windows w = r.windows();
        final long issuedAt = now - (w.backdate() != null ? w.backdate().millis() : 0L);

        final DurationCalculator.Term term = calculator.compute(r, measure, precedent);
        final DurationSpec fin = term.duration();
        // An appended term runs from the end of the term being followed; every other term runs from the issue time.
        final long startsAt = DurationCalculator.startsAt(issuedAt, precedingUntil);
        final long expiresAt = DurationCalculator.expiresAt(fin, startsAt != 0L ? startsAt : issuedAt, measure);
        final long behaviourMask = warned ? 0L : MechanismApplier.behaviourMaskOf(r, measure);
        final boolean stayed = w.stay() != null;
        // A downgraded offence is a plain warning; the suspended sentence belongs to the measure that was not imposed.
        final boolean suspended = !warned && w.suspend() != null;

        // The heaviest sanctions come into force only on a second signature. The deadline runs from the moment of issuance, not from a backdated issue time; an offence downgraded to a warning demands nothing.
        final CosignConfig signing = cosign.get();
        final long cosignUntil = !warned && signing.requires(measure, fin) ? now + signing.windowMs() : 0L;

        final ExecutionOutcome base = new ExecutionOutcome(-1L, measure, fin, expiresAt, startsAt,
                behaviourMask, precedent.priorSanctions(), term.escalated(), 0, 0, stayed,
                suspended, cosignUntil != 0L, warned, precedent.priorWarnings() + 1, r.warnFirst());

        if (r.flags().dryRun()) {
            runMain(() -> {
                reporter.preview(issuer, r, target, base, issuedAt, staff);
                observer.onIssued(-1L, true);
            });
            return;
        }

        targets.remember(target);

        recorder.persist(new SanctionRecorder.Draft(r, target, base, term, precedent, staff, issuer.getName(),
                        q.rankId(), issuedAt, cosignUntil, now))
                // The activations follow the record: a sanction that failed to persist must not bring deferred ones into force.
                .thenCompose(id -> storage.activateStays(uuid.toString(), now)
                        .thenCompose(act -> storage.activateSuspended(uuid.toString(), r.rule(), now)
                                .thenApply(sact -> withId(base, id, act, sact))))
                .whenComplete((outcome, err) -> runMain(() -> {
                    if (err != null) {
                        final String message = rootMessage(err);
                        reporter.reply(issuer, MessageKey.ERROR_ENFORCE_FAILED, Arg.s("error", message));
                        log.error("enforce", err, "sanction execution failed for %s", target.name());
                        observer.onRejected(message);
                        return;
                    }
                    mechanism.apply(uuid, r, outcome);
                    reporter.issued(issuer, r, target, outcome, issuedAt, staff, q.rankId());
                    observer.onIssued(outcome.banId(), false);
                    log.info("enforce", "%s -> %s [%s] rule=%s by=%s id=%d%s%s",
                            target.name(), outcome.effectiveMeasure(),
                            outcome.finalDuration().format(),
                            r.rule() != null ? r.rule() : "-", staff, outcome.banId(),
                            outcome.warned() ? " (warning)" : "",
                            r.weaveParent() != 0L ? " woven=#" + r.weaveParent() : "");
                }));
    }

    // ----------------------------------------------------------------------
    // Helpers
    // ----------------------------------------------------------------------

    /** Reports whether the warn-first gate downgrades the offence: a quota is declared, is not bypassed, and is not yet used up. */
    private static boolean warnGate(final ResolvedSanction r, final Precedent precedent) {
        return r.warnFirst() > 0
                && !r.flags().now()
                && r.measure() != Measure.WARN
                && precedent.priorWarnings() < r.warnFirst();
    }

    /** Records the evidence stated with an amendment and reports the record to the amending sender. */
    private void attach(final CommandSender issuer, final long id, final ResolvedSanction.Exhibit exhibit,
                        final long now) {
        // This method runs on the main thread, where the issuer's rank may be read from live permissions.
        storage.addEvidence(id, exhibit.url(), exhibit.type(), issuer.getName(), reporter.rankOf(issuer), now)
                .whenComplete((evidenceId, err) -> runMain(() -> {
                    if (err != null) {
                        reporter.reply(issuer, MessageKey.ERROR_ENFORCE_FAILED, Arg.s("error", rootMessage(err)));
                        log.error("amend", err, "evidence record failed for sanction #%d", id);
                        return;
                    }
                    reporter.reply(issuer, MessageKey.EVIDENCE_ADDED, Arg.n("id", id), Arg.n("evidence", evidenceId));
                }));
    }

    private static ExecutionOutcome withId(final ExecutionOutcome base, final long id,
                                           final int stays, final int suspendedActivated) {
        return new ExecutionOutcome(id, base.effectiveMeasure(), base.finalDuration(),
                base.expiresAt(), base.startsAt(), base.behaviourMask(), base.priorSanctions(), base.escalated(),
                stays, suspendedActivated, base.stayed(), base.suspended(), base.unsigned(),
                base.warned(), base.warningNumber(), base.warnRequired());
    }

    /** Reports a failed attempt to the issuer and to the observer, on the main thread. */
    private void fail(final CommandSender issuer, final IssueObserver observer, final Throwable err) {
        final String message = rootMessage(err);
        runMain(() -> {
            reporter.reply(issuer, MessageKey.ERROR_ENFORCE_FAILED, Arg.s("error", message));
            observer.onRejected(message);
        });
    }

    private void runMain(final Runnable task) {
        plugin.getServer().getScheduler().runTask(plugin, task);
    }

    private static String rootMessage(final Throwable t) {
        Throwable c = t;
        while (c.getCause() != null) {
            c = c.getCause();
        }
        final String m = c.getMessage();
        return m != null ? m : c.getClass().getSimpleName();
    }
}