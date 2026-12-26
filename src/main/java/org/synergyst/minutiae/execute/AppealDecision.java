package org.synergyst.minutiae.execute;

import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.message.Arg;
import org.synergyst.minutiae.message.MessageKey;
import org.synergyst.minutiae.message.MessageService;
import org.synergyst.minutiae.notify.NotificationService;
import org.synergyst.minutiae.storage.AppealFiling;
import org.synergyst.minutiae.storage.AppealGround;
import org.synergyst.minutiae.storage.AppealView;
import org.synergyst.minutiae.storage.FilingResult;
import org.synergyst.minutiae.storage.PartyRole;
import org.synergyst.minutiae.storage.PartyRow;
import org.synergyst.minutiae.storage.SanctionView;
import org.synergyst.minutiae.storage.Storage;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Records a verdict against a pending appeal and applies its consequences, and admits the claims staff file.
 *
 * <p>Every entry point that decides an appeal (the command tree, the web panel) delegates here, so the pending guard, the recusals, the lift gates, the reviewer reply, the staff notification, the notice to the parties, and the lift that follows an acceptance are identical irrespective of where the verdict originates.
 *
 * <p>A reviewer is recused in three cases, for either verdict. A party of the appeal may not decide it, whatever grants that sender holds: its appellant, the subject of the sanction, and a staff member who opened or entered the case. The sender that issued the sanction may not decide an appeal against it; the issuer is the sender recorded at issuance, not the attributed staff name, so issuing under another name does not lift the recusal. A reviewer who decided an earlier appeal of the same round may not decide a later one, so a repeated appeal is always heard by someone else. The console is exempt from all of them: it is the authority of last resort on a server with a single staff member.
 *
 * <p>An acceptance lifts the sanction, so the reviewer must be able to lift it. The target-dependent lift gates are therefore evaluated before the verdict is persisted, and an appeal is never recorded as accepted while its sanction stays in force. A denial lifts nothing and is not gated.
 *
 * <p>A denial closes the sanction to further appeal when the subject is a party of the case and the denial is the last one the round admits or is declared final. The round limit counts the cases the subject is a party of; a case staff filed alone is not counted, and its denial closes nothing, since it decided no claim of the subject. Over a provisional hold that no amendment has confirmed a denial closes nothing and cannot be declared final: the hold is not the decision yet. Reopening starts a new round: the count and the reviewer recusals begin again. The subject of a sanction does not reopen it; the console is exempt.
 *
 * <p>A staff member contests a sanction through {@link #contest}: the claim enters the pending case of the sanction, or opens one when none is pending. Such a party is recused like any other, and its claims count toward no limit.
 *
 * <p>The verdict is persisted through a storage update guarded on the pending status; when two reviewers decide concurrently exactly one update succeeds and the other reviewer is told the appeal is already decided. An accepted appeal lifts the sanction under the vacate kind: acceptance asserts the sanction was wrongly issued or excessive, so the record leaves precedent.
 *
 * <p>The class holds no platform reference. Storage access runs on the asynchronous scheduler; every reply, notification, and party lookup is handed to the main-thread executor supplied at construction, and the lift goes through the {@link LiftPath} contract. The class holds no mutable state and is safe to invoke from any thread.
 */
public final class AppealDecision {

    private static final String STATUS_PENDING = "PENDING";
    private static final String STATUS_ACCEPTED = "ACCEPTED";
    private static final String STATUS_DENIED = "DENIED";

    private final KernelLogger log;
    private final Storage storage;
    private final MessageService messages;
    private final NotificationService notifications;
    private final LiftPath lift;
    private final Supplier<AppealConfig> limits;
    private final Executor main;
    private final Function<String, CommandSender> online;

    /**
     * Creates the decision path.
     *
     * @param log           diagnostic logger
     * @param storage       persistence backend
     * @param messages      localisation service
     * @param notifications staff notification service
     * @param lift          lift path gated before and applied after an acceptance
     * @param limits        appeal limits deciding which denial is the last
     * @param main          executor that runs a task on the server main thread
     * @param online        resolves a party name to the connected sender of that name, or null when none is connected; invoked on the main-thread executor only
     */
    public AppealDecision(final KernelLogger log,
                          final Storage storage,
                          final MessageService messages,
                          final NotificationService notifications,
                          final LiftPath lift,
                          final Supplier<AppealConfig> limits,
                          final Executor main,
                          final Function<String, CommandSender> online) {
        this.log = log;
        this.storage = storage;
        this.messages = messages;
        this.notifications = notifications;
        this.lift = lift;
        this.limits = limits;
        this.main = main;
        this.online = online;
    }

    /**
     * Decides a pending appeal on behalf of a reviewer without declaring the verdict final.
     *
     * @param actor    the reviewing sender; receives the outcome reply and is recorded as the reviewer
     * @param appealId the appeal identifier
     * @param accepted {@code true} to accept the appeal and lift the sanction, {@code false} to deny it
     * @param reason   the verdict reason, or null
     * @return a stage that completes once the outcome is handed to the main-thread executor; it never completes exceptionally
     */
    public CompletableFuture<Void> decide(final CommandSender actor, final long appealId, final boolean accepted,
                                          final String reason) {
        return decide(actor, appealId, accepted, false, reason);
    }

    /**
     * Decides a pending appeal on behalf of a reviewer.
     *
     * <p>The outcome is reported to the reviewer through the message service: not found, already decided, recused, refused by a lift gate, accepted, or denied. A blank reason is treated as absent.
     *
     * @param actor    the reviewing sender; receives the outcome reply and is recorded as the reviewer
     * @param appealId the appeal identifier
     * @param accepted {@code true} to accept the appeal and lift the sanction, {@code false} to deny it
     * @param closing  whether a denial closes the sanction to further appeal regardless of the round limit; ignored for an acceptance and for a case the subject is no party of, refused over an unconfirmed provisional hold
     * @param reason   the verdict reason, or null
     * @return a stage that completes once the outcome is handed to the main-thread executor; it never completes exceptionally
     */
    public CompletableFuture<Void> decide(final CommandSender actor, final long appealId, final boolean accepted,
                                          final boolean closing, final String reason) {
        final String verdict = reason == null || reason.isBlank() ? null : reason.trim();
        final long now = System.currentTimeMillis();

        return storage.findAppeal(appealId).thenCompose(appeal -> {
            if (appeal == null) {
                runMain(() -> messages.send(actor, MessageKey.APPEAL_NOT_FOUND, Arg.n("id", appealId)));
                return done();
            }
            if (!STATUS_PENDING.equals(appeal.status())) {
                runMain(() -> messages.send(actor, MessageKey.APPEAL_ALREADY_DECIDED, Arg.n("id", appealId)));
                return done();
            }
            return storage.findSanction(appeal.banId()).thenCompose(view ->
                    storage.appealRound(appeal.banId()).thenCompose(round ->
                            storage.listParties(appealId).thenCompose(parties ->
                                    weigh(actor, appeal, view, round, parties, accepted, closing, verdict, now))));
        }).exceptionally(err -> {
            log.error("appeal", err, "decision failed for appeal #%d", appealId);
            runMain(() -> messages.send(actor, MessageKey.ERROR_ENFORCE_FAILED, Arg.s("error", rootMessage(err))));
            return null;
        });
    }

    /** Applies the recusals, the rules of an unconfirmed hold, and the lift gates to a pending appeal, and persists the verdict when nothing refuses it. */
    private CompletableFuture<Void> weigh(final CommandSender actor, final AppealView appeal, final SanctionView view,
                                          final List<AppealView> round, final List<PartyRow> parties,
                                          final boolean accepted, final boolean closing, final String verdict,
                                          final long now) {
        final String reviewer = actor.getName();
        final long appealId = appeal.id();
        final boolean exempt = actor instanceof ConsoleCommandSender;

        // A sanctioned staff member who holds the review grant remains a party of the case: the appellant and the subject of the sanction decide nothing in it, for either verdict.
        if (!exempt && ownCase(actor, reviewer, appeal, view)) {
            runMain(() -> messages.send(actor, MessageKey.APPEAL_RECUSED_SUBJECT, Arg.n("id", appealId)));
            return done();
        }
        // A staff member who opened or entered the case argues one side of it and does not rule on it.
        if (!exempt && entered(actor, reviewer, parties)) {
            runMain(() -> messages.send(actor, MessageKey.APPEAL_RECUSED_PARTY, Arg.n("id", appealId)));
            return done();
        }
        // Nobody rules on their own decision: the issuer of the sanction may neither uphold nor overturn it.
        if (!exempt && view != null && view.issuer().equals(reviewer)) {
            runMain(() -> messages.send(actor, MessageKey.APPEAL_RECUSED, Arg.n("id", appealId)));
            return done();
        }
        // A repeated appeal is a second look, so it goes to a reviewer who has not ruled in this round.
        if (!exempt && decidedEarlier(round, appealId, reviewer)) {
            runMain(() -> messages.send(actor, MessageKey.APPEAL_RECUSED_REVIEWER, Arg.n("id", appealId)));
            return done();
        }
        // A provisional hold is not the decision yet: a denial over it settles only whether the hold could be imposed, so it neither closes the sanction nor can be declared final.
        final boolean hold = view != null && view.provisional() == 1;
        if (!accepted && closing && hold) {
            runMain(() -> messages.send(actor, MessageKey.APPEAL_FINAL_PROVISIONAL, Arg.n("id", appeal.banId())));
            return done();
        }
        // A sanction that is absent or already lifted has nothing left to gate; the acceptance proceeds and the lift path reports that condition itself. The gate reports its own refusal to the reviewer.
        if (accepted && view != null && view.liftedAt() == 0L && !lift.gate(actor, view)) {
            return done();
        }
        // Only a denial of a claim of the subject can exhaust the subject's appeals.
        final boolean last = !accepted && !hold && appeal.subjectFiled()
                && (closing || exhausts(round, appealId, limits.get().maxPerSanction()));
        return persist(actor, reviewer, appeal, parties, accepted, last, closing, verdict, now);
    }

    /**
     * Files the claim of a staff member against a sanction: the claim enters the pending case of the sanction, or opens one when none is pending.
     *
     * <p>The outcome is reported to the sender. A lifted sanction is not contested. A provisional hold that no amendment has confirmed admits a claim about authority only. The subject of the sanction is refused: the subject files through the appeal command, where the limits apply.
     *
     * @param actor  the filing sender
     * @param banId  the sanction identifier
     * @param ground ground of the claim
     * @param text   statement of the claim
     * @return a stage yielding the identifier of the case the sender opened or entered, or zero when the claim was refused; it never completes exceptionally
     */
    public CompletableFuture<Long> contest(final CommandSender actor, final long banId, final AppealGround ground,
                                           final String text) {
        final long now = System.currentTimeMillis();
        final String statement = text == null ? "" : text.trim();
        return storage.findSanction(banId).thenCompose(view -> {
            if (view == null) {
                runMain(() -> messages.send(actor, MessageKey.LIFT_NOT_FOUND, Arg.n("id", banId)));
                return refused();
            }
            if (view.liftedAt() != 0L) {
                runMain(() -> messages.send(actor, MessageKey.LIFT_ALREADY, Arg.n("id", banId)));
                return refused();
            }
            if (view.provisional() == 1 && ground != AppealGround.ULTRA_VIRES) {
                runMain(() -> messages.send(actor, MessageKey.APPEAL_PROVISIONAL, Arg.n("id", banId)));
                return refused();
            }
            return storage.resolveName(view.uuid()).thenCompose(subject -> {
                // A claim filed here counts toward no limit, so the subject does not file one: a sanctioned holder of the grant would otherwise appeal without bound.
                if (SanctionLift.ownSanction(actor, view, subject)) {
                    runMain(() -> messages.send(actor, MessageKey.ERROR_OWN_SANCTION, Arg.n("id", banId)));
                    return refused();
                }
                final String account = actor instanceof Player player ? player.getUniqueId().toString() : "";
                return storage.fileAppeal(new AppealFiling(banId, account, actor.getName(), PartyRole.STAFF, ground,
                        statement, now)).<Long>thenApply(filed -> {
                    runMain(() -> announce(actor, banId, ground, statement, filed));
                    return filed.outcome() == FilingResult.Outcome.DUPLICATE ? 0L : filed.appealId();
                });
            });
        }).exceptionally(err -> {
            log.error("appeal", err, "claim failed for sanction #%d", banId);
            runMain(() -> messages.send(actor, MessageKey.ERROR_ENFORCE_FAILED, Arg.s("error", rootMessage(err))));
            return 0L;
        });
    }

    /** Reports a filed staff claim to its sender and to staff. Runs on the main-thread executor. */
    private void announce(final CommandSender actor, final long banId, final AppealGround ground,
                          final String statement, final FilingResult filed) {
        if (filed.outcome() == FilingResult.Outcome.DUPLICATE) {
            messages.send(actor, MessageKey.APPEAL_PARTY_ALREADY, Arg.n("appeal", filed.appealId()));
            return;
        }
        messages.send(actor, filed.outcome() == FilingResult.Outcome.OPENED
                        ? MessageKey.APPEAL_SUBMITTED : MessageKey.APPEAL_JOINED,
                Arg.n("id", banId), Arg.n("appeal", filed.appealId()));
        notifications.dispatch(List.of(), MessageKey.NOTIFY_CONTEST,
                Arg.s("staff", actor.getName()),
                Arg.n("id", banId),
                Arg.n("appeal", filed.appealId()),
                Arg.key("ground", MessageKey.groundKey(ground)),
                Arg.s("text", statement));
        log.info("appeal", "%s entered appeal #%d on sanction #%d (%s)", actor.getName(), filed.appealId(), banId, ground);
    }

    /**
     * Opens a sanction to appeal again and starts a new appeal round.
     *
     * @param actor  the reopening sender
     * @param banId  the sanction identifier
     * @param reason the reason recorded in the audit trail, or null
     * @return a stage that completes once the outcome is handed to the main-thread executor; it never completes exceptionally
     */
    public CompletableFuture<Void> reopen(final CommandSender actor, final long banId, final String reason) {
        final String detail = reason == null || reason.isBlank() ? null : reason.trim();
        final long now = System.currentTimeMillis();
        return storage.findSanction(banId).thenCompose(view -> {
            if (view == null) {
                runMain(() -> messages.send(actor, MessageKey.LIFT_NOT_FOUND, Arg.n("id", banId)));
                return done();
            }
            if (view.liftedAt() != 0L) {
                runMain(() -> messages.send(actor, MessageKey.LIFT_ALREADY, Arg.n("id", banId)));
                return done();
            }
            // A new round benefits the subject alone, so the subject does not grant it: otherwise a final denial would bind everyone but a sanctioned holder of the reopening grant. A player is identified by account, any other sender by the stored name of the subject.
            return storage.resolveName(view.uuid()).thenCompose(subject -> {
                if (SanctionLift.ownSanction(actor, view, subject)) {
                    runMain(() -> messages.send(actor, MessageKey.ERROR_OWN_SANCTION, Arg.n("id", banId)));
                    return done();
                }
                return storage.reopenAppeals(banId, actor.getName(), now, detail).thenAccept(rows -> runMain(() -> {
                    // Zero rows means the sanction was lifted between the read and the write.
                    messages.send(actor, rows > 0 ? MessageKey.APPEAL_REOPENED : MessageKey.LIFT_ALREADY, Arg.n("id", banId));
                    if (rows > 0) {
                        log.info("appeal", "sanction #%d reopened to appeal by %s", banId, actor.getName());
                    }
                }));
            });
        }).exceptionally(err -> {
            log.error("appeal", err, "reopening failed for sanction #%d", banId);
            runMain(() -> messages.send(actor, MessageKey.ERROR_ENFORCE_FAILED, Arg.s("error", rootMessage(err))));
            return null;
        });
    }

    /** Reports whether a reviewer is the appellant of the case by name, or the subject of the sanction by account. Names compare without regard to case, as account names do; the account comparison covers a subject whose name differs from the one the appeal was submitted under. */
    private static boolean ownCase(final CommandSender actor, final String reviewer, final AppealView appeal,
                                   final SanctionView view) {
        if (reviewer.equalsIgnoreCase(appeal.appellant())) {
            return true;
        }
        return view != null && actor instanceof Player player && player.getUniqueId().toString().equals(view.uuid());
    }

    /** Reports whether a reviewer is recorded as a party of the case: by account when both sides have one, and by name without regard to case. */
    private static boolean entered(final CommandSender actor, final String reviewer, final List<PartyRow> parties) {
        final String account = actor instanceof Player player ? player.getUniqueId().toString() : "";
        for (final PartyRow party : parties) {
            if (reviewer.equalsIgnoreCase(party.name()) || (!account.isEmpty() && account.equals(party.uuid()))) {
                return true;
            }
        }
        return false;
    }

    private static boolean decidedEarlier(final List<AppealView> round, final long appealId, final String reviewer) {
        for (final AppealView prior : round) {
            if (prior.id() != appealId && reviewer.equals(prior.reviewer())) {
                return true;
            }
        }
        return false;
    }

    /** Reports whether a denial of an appeal uses up the round: the appeal belongs to the current round, and the cases of the round the subject is a party of reach the limit. An appeal filed before the round began exhausts nothing. */
    private static boolean exhausts(final List<AppealView> round, final long appealId, final int limit) {
        int filed = 0;
        boolean member = false;
        for (final AppealView prior : round) {
            if (prior.subjectFiled()) {
                filed++;
            }
            member |= prior.id() == appealId;
        }
        return member && filed >= limit;
    }

    /** Persists the verdict under the pending guard, closes the sanction after a last denial, and hands the row count to the main-thread conclusion. */
    private CompletableFuture<Void> persist(final CommandSender actor, final String reviewer, final AppealView appeal,
                                            final List<PartyRow> parties, final boolean accepted, final boolean last,
                                            final boolean closing, final String verdict, final long now) {
        return storage.decideAppeal(appeal.id(), accepted ? STATUS_ACCEPTED : STATUS_DENIED, verdict, reviewer, now)
                .thenCompose(rows -> closeIfLast(appeal, reviewer, rows, last, closing, now))
                .thenAccept(rows -> runMain(() -> conclude(actor, reviewer, appeal, parties, rows, accepted, last, verdict)));
    }

    private CompletableFuture<Integer> closeIfLast(final AppealView appeal, final String reviewer, final int rows,
                                                   final boolean last, final boolean closing, final long now) {
        if (rows == 0 || !last) {
            return CompletableFuture.completedFuture(rows);
        }
        // The verdict is already persisted; a failed closure is logged and must not hide it from the reviewer.
        return storage.closeAppeals(appeal.banId(), reviewer, now, closing ? "final denial" : "appeal limit reached")
                .handle((closed, err) -> {
                    if (err != null) {
                        log.warn("appeal", "closure failed for sanction #%d: %s", appeal.banId(), err.getMessage());
                    }
                    return rows;
                });
    }

    /**
     * Applies the consequences of a persisted verdict. Runs on the main-thread executor.
     */
    private void conclude(final CommandSender actor, final String reviewer, final AppealView appeal,
                          final List<PartyRow> parties, final int rows, final boolean accepted, final boolean last,
                          final String verdict) {
        // Zero rows means a concurrent reviewer won the guarded update between the status read and this write; nothing was decided by this call.
        if (rows == 0) {
            messages.send(actor, MessageKey.APPEAL_ALREADY_DECIDED, Arg.n("id", appeal.id()));
            return;
        }
        messages.send(actor, accepted ? MessageKey.APPEAL_ACCEPTED : MessageKey.APPEAL_DENIED, Arg.n("id", appeal.id()));
        if (last) {
            messages.send(actor, MessageKey.APPEAL_FINAL, Arg.n("id", appeal.banId()));
        }

        // The verdict fragment travels as a keyed argument so that each recipient reads it in their own locale.
        final MessageKey verdictKey = accepted ? MessageKey.APPEAL_STATUS_ACCEPTED : MessageKey.APPEAL_STATUS_DENIED;
        notifications.dispatch(List.of(), MessageKey.NOTIFY_APPEAL_DECISION,
                Arg.n("appeal", appeal.id()),
                Arg.n("id", appeal.banId()),
                Arg.key("verdict", verdictKey),
                Arg.s("reviewer", reviewer));

        // Every connected party is told the verdict; the appellant is named first, which also covers a case recorded without parties. An absent subject observes the outcome through the sanction itself: a lifted sanction no longer applies, a denied appeal leaves it in force.
        final Set<String> informed = new LinkedHashSet<>();
        informed.add(appeal.appellant());
        for (final PartyRow party : parties) {
            informed.add(party.name());
        }
        for (final String name : informed) {
            final CommandSender party = online.apply(name);
            if (party == null) {
                continue;
            }
            messages.send(party, MessageKey.APPEAL_DECIDED_SUBJECT,
                    Arg.n("appeal", appeal.id()),
                    Arg.key("verdict", verdictKey),
                    Arg.s("reason", verdict != null ? verdict : "-"));
            if (last) {
                messages.send(party, MessageKey.APPEAL_FINAL, Arg.n("id", appeal.banId()));
            }
        }

        if (accepted) {
            // The fallback lift reason is persisted, so it is rendered in the default locale rather than the reviewer's: a stored string cannot be re-localised per viewer.
            lift.lift(actor, appeal.banId(), LiftKind.VACATE,
                    verdict != null ? verdict : messages.plain((String) null, MessageKey.APPEAL_LIFT_REASON));
        }
    }

    private static CompletableFuture<Void> done() {
        return CompletableFuture.completedFuture(null);
    }

    private static CompletableFuture<Long> refused() {
        return CompletableFuture.completedFuture(0L);
    }

    private void runMain(final Runnable task) {
        main.execute(task);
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