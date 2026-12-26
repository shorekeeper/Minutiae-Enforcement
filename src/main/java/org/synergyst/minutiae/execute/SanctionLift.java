package org.synergyst.minutiae.execute;

import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.synergyst.minutiae.behaviour.Behaviour;
import org.synergyst.minutiae.behaviour.BehaviourEffects;
import org.synergyst.minutiae.behaviour.BehaviourManager;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.message.Arg;
import org.synergyst.minutiae.message.MessageKey;
import org.synergyst.minutiae.message.MessageService;
import org.synergyst.minutiae.name.NameService;
import org.synergyst.minutiae.net.NetworkBus;
import org.synergyst.minutiae.notify.NotificationService;
import org.synergyst.minutiae.rank.RankConfig;
import org.synergyst.minutiae.storage.BehaviourRow;
import org.synergyst.minutiae.storage.SanctionView;
import org.synergyst.minutiae.storage.Storage;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Lifts, cascades, bulk-lifts, and reinstates sanctions, reversing or restoring their in-session effects.
 *
 * <p>A single lift resolves the target sanction, verifies it has not already been lifted, enforces the target-dependent permission gates, clears its active and stayed flags while stamping lift metadata (kind, actor, reason, optional probation window), and appends an audit entry. When the target is online, the player's behavioural state is recomputed from their remaining active sanctions and any concealment is reversed, so that lifting one of several overlapping sanctions removes only that sanction's contribution.
 *
 * <p>Two permission gates depend on the loaded sanction and are enforced here rather than in the resolver: lifting a sanction issued by another staff member requires the foreign-lift node, and lifting a connection-blocking sanction requires the blocking-lift node. Both gates apply to every entry path, including appeal acceptance and the web panel.
 *
 * <p>A cascade lift extends the operation over the whole joinder chain of the target. Chain members are lifted under the root's kind and reason; the target-dependent gates are evaluated on the root only, since the cascade grant itself is the senior authority. Cascade persistence runs on the asynchronous continuation of the chain query, joining per-member storage stages; the scheduler is virtual-thread-per-task, so a join never starves a carrier thread.
 *
 * <p>A bulk lift removes every unlifted, effective sanction matching a rule or staff criterion in one transaction, always under the vacate kind. The command surface requires an explicit preview-then-confirm sequence. Behavioural reconciliation after a bulk lift covers players online on this instance; subjects online elsewhere reconcile on their next join, which is the accepted bound of a criterion-wide operation whose affected subjects are not enumerated.
 *
 * <p>An unlift reverses an erroneous lift: the lift metadata is cleared, the active flag is recomputed from the sanction's temporal state, behavioural constraints are re-applied to an online subject, and a restored connection-blocking sanction removes an online, non-shadowed subject from the server.
 *
 * <p>All storage access runs on the asynchronous scheduler; every player-facing and entity-touching action is marshalled to the main thread.
 */
public final class SanctionLift implements LiftPath {

    private final KernelLogger log;
    private final Storage storage;
    private final MessageService messages;
    private final BehaviourManager behaviourManager;
    private final BehaviourEffects behaviourEffects;
    private final Supplier<BroadcastConfig> broadcast;
    private final RankConfig ranks;
    private final NetworkBus network;
    private final NotificationService notifications;
    private final NameService names;
    private final JavaPlugin plugin;

    /** Permission node allowing a lift of another staff member's sanction. */
    public static final String PERMISSION_FOREIGN = "minutiae.lift.foreign";

    /** Permission node allowing a lift of a connection-blocking sanction. */
    public static final String PERMISSION_BLOCKING = "minutiae.lift.blocking";

    public SanctionLift(final KernelLogger log,
                        final Storage storage,
                        final MessageService messages,
                        final BehaviourManager behaviourManager,
                        final BehaviourEffects behaviourEffects,
                        final Supplier<BroadcastConfig> broadcast,
                        final RankConfig ranks,
                        final NetworkBus network,
                        final NotificationService notifications,
                        final NameService names,
                        final JavaPlugin plugin) {
        this.log = log;
        this.storage = storage;
        this.messages = messages;
        this.behaviourManager = behaviourManager;
        this.behaviourEffects = behaviourEffects;
        this.broadcast = broadcast;
        this.ranks = ranks;
        this.network = network;
        this.notifications = notifications;
        this.names = names;
        this.plugin = plugin;
    }

    // ----------------------------------------------------------------------
    // Entry points
    // ----------------------------------------------------------------------

    /**
     * Lifts a sanction under a fully resolved description.
     *
     * @param actor the command sender performing the lift
     * @param id    the sanction identifier
     * @param spec  the resolved lift description
     */
    public void lift(final CommandSender actor, final long id, final ResolvedLift spec) {
        final String rankId = ranks.resolve(actor);
        final long now = System.currentTimeMillis();
        // A sanction contested in a pending appeal is not lifted under a kind that keeps it in precedent: a pardon or a served term would settle, outside the case, what the case is about. Vacating gives the appellant everything the appeal could, so it stays open, as does every kind to the console. The check and the lift are separate storage operations; an appeal filed between them is not caught.
        final CompletableFuture<Long> disputed = spec.kind() == LiftKind.VACATE || actor instanceof ConsoleCommandSender
                ? CompletableFuture.completedFuture(0L) : storage.pendingAppeal(id);
        disputed.thenCompose(pending -> pending != 0L ? held(actor, id, pending) : storage.findSanction(id).thenAccept(view -> {
            if (view == null) {
                runMain(() -> messages.send(actor, MessageKey.LIFT_NOT_FOUND, Arg.n("id", id)));
                return;
            }
            if (view.liftedAt() != 0L) {
                runMain(() -> messages.send(actor, MessageKey.LIFT_ALREADY, Arg.n("id", id)));
                return;
            }
            if (!gate(actor, view)) {
                return;
            }
            if (spec.dryRun()) {
                preview(actor, view, spec);
                return;
            }
            if (spec.cascade()) {
                cascade(actor, rankId, view, spec, now);
                return;
            }
            single(actor, rankId, view, spec, now, true);
        })).exceptionally(err -> {
            runMain(() -> messages.send(actor, MessageKey.ERROR_ENFORCE_FAILED,
                    Arg.s("error", rootMessage(err))));
            return null;
        });
    }

    /**
     * Lifts a sanction under a kind with a plain reason and no modifiers. Serves callers carrying no operator token stream: appeal acceptance and the web panel.
     *
     * @param actor  the command sender performing the lift
     * @param id     the sanction identifier
     * @param kind   the lift kind
     * @param reason optional lift reason, or null
     */
    @Override
    public void lift(final CommandSender actor, final long id,
                     final LiftKind kind, final String reason) {
        lift(actor, id, ResolvedLift.plain(kind).withReason(reason));
    }

    /**
     * Lifts a sanction under the vacate kind, the historical default.
     *
     * @param actor  the command sender performing the lift
     * @param id     the sanction identifier
     * @param reason optional lift reason, or null
     */
    public void lift(final CommandSender actor, final long id, final String reason) {
        lift(actor, id, LiftKind.VACATE, reason);
    }

    /**
     * Reports how many sanctions a bulk lift would affect.
     *
     * @param actor     the requesting sender
     * @param criterion the criterion column
     * @param value     the matched value
     */
    public void previewBulk(final CommandSender actor, final Storage.BulkCriterion criterion,
                            final String value) {
        ownAmong(actor, criterion, value).thenCompose(own -> {
            if (own != 0L) {
                denyOwn(actor, own);
                return CompletableFuture.<Integer>completedFuture(null);
            }
            return storage.countLiftable(criterion, value);
        }).thenAccept(count -> runMain(() -> {
            // A null count is the refusal already reported.
            if (count == null) {
                return;
            }
            if (count == 0) {
                messages.send(actor, MessageKey.LIFT_BULK_EMPTY, Arg.s("value", value));
            } else {
                messages.send(actor, MessageKey.LIFT_BULK_PREVIEW,
                        Arg.n("count", count), Arg.s("value", value));
            }
        }));
    }

    /**
     * Executes a bulk lift under the vacate kind and reconciles every player online on this instance.
     *
     * @param actor     the executing sender
     * @param criterion the criterion column
     * @param value     the matched value
     * @param reason    optional lift reason, or null
     */
    public void bulkLift(final CommandSender actor, final Storage.BulkCriterion criterion,
                         final String value, final String reason) {
        final long now = System.currentTimeMillis();
        // A criterion that reaches a sanction of the acting sender is refused whole: lifting the rest would leave the count of the preview and the outcome apart, and the console can run it.
        ownAmong(actor, criterion, value).thenCompose(own -> {
                    if (own != 0L) {
                        denyOwn(actor, own);
                        return CompletableFuture.<Integer>completedFuture(null);
                    }
                    return storage.bulkLift(criterion, value, actor.getName(), now, reason);
                })
                .whenComplete((count, err) -> runMain(() -> {
                    if (err != null) {
                        messages.send(actor, MessageKey.ERROR_ENFORCE_FAILED,
                                Arg.s("error", rootMessage(err)));
                        log.error("lift", err, "bulk lift failed for %s=%s",
                                criterion, value);
                        return;
                    }
                    // A null count is the refusal already reported.
                    if (count == null) {
                        return;
                    }
                    if (count == 0) {
                        messages.send(actor, MessageKey.LIFT_BULK_EMPTY, Arg.s("value", value));
                        return;
                    }
                    for (final Player online : plugin.getServer().getOnlinePlayers()) {
                        reconcileUuid(online.getUniqueId(), now, false);
                    }
                    messages.send(actor, MessageKey.LIFT_BULK_DONE,
                            Arg.n("count", count), Arg.s("value", value));
                    notifications.dispatch(List.of(), MessageKey.NOTIFY_BULK_LIFT,
                            Arg.s("staff", actor.getName()),
                            Arg.n("count", count),
                            Arg.s("value", value));
                    log.info("lift", "bulk lift %s=%s removed %d sanction(s), by %s",
                            criterion, value, count, actor.getName());
                }));
    }

    /**
     * Reverses an erroneous lift.
     *
     * @param actor  the reinstating sender
     * @param id     the sanction identifier
     * @param reason optional reinstatement reason, or null
     */
    public void unlift(final CommandSender actor, final long id, final String reason) {
        final long now = System.currentTimeMillis();
        storage.findSanction(id).thenAccept(view -> {
            if (view == null) {
                runMain(() -> messages.send(actor, MessageKey.LIFT_NOT_FOUND, Arg.n("id", id)));
                return;
            }
            if (view.liftedAt() == 0L) {
                runMain(() -> messages.send(actor, MessageKey.UNLIFT_NOT_LIFTED, Arg.n("id", id)));
                return;
            }
            storage.unliftSanction(id, actor.getName(), now, reason)
                    .whenComplete((rows, err) -> runMain(() -> {
                        if (err != null) {
                            messages.send(actor, MessageKey.ERROR_ENFORCE_FAILED,
                                    Arg.s("error", rootMessage(err)));
                            log.error("lift", err, "unlift failed for sanction #%d", id);
                            return;
                        }
                        if (rows == 0) {
                            messages.send(actor, MessageKey.UNLIFT_NOT_LIFTED, Arg.n("id", id));
                            return;
                        }
                        bringIntoForce(view, now);
                        network.publishBehaviourSync(UUID.fromString(view.uuid()));
                        messages.send(actor, MessageKey.UNLIFT_SUCCESS,
                                Arg.n("id", id), Arg.s("target", nameOf(view.uuid())));
                        notifications.dispatch(List.of(), MessageKey.NOTIFY_UNLIFT,
                                Arg.s("staff", actor.getName()),
                                Arg.n("id", id),
                                Arg.s("target", nameOf(view.uuid())));
                        log.info("lift", "#%d reinstated by %s", id, actor.getName());
                    }));
        }).exceptionally(err -> {
            runMain(() -> messages.send(actor, MessageKey.ERROR_ENFORCE_FAILED,
                    Arg.s("error", rootMessage(err))));
            return null;
        });
    }

    // ----------------------------------------------------------------------
    // Gates and preview
    // ----------------------------------------------------------------------

    /**
     * Enforces the target-dependent gates: own sanction, foreign issuer, and blocking measure. The first is not a grant: the subject of a sanction does not lift it, whatever the subject holds. A failing gate reports to the actor and returns false.
     *
     * @param actor the lifting sender
     * @param view  the loaded sanction
     * @return {@code true} when both gates pass
     */
    @Override
    public boolean gate(final CommandSender actor, final SanctionView view) {
        // Checked ahead of the grants: no grant makes a sender the judge of a sanction imposed on that sender, and this gate serves every entry path, the panel and an accepted appeal included.
        if (ownSanction(actor, view, nameOf(view.uuid()))) {
            runMain(() -> messages.send(actor, MessageKey.ERROR_OWN_SANCTION, Arg.n("id", view.id())));
            return false;
        }
        if (foreignTo(view, actor.getName()) && !actor.hasPermission(PERMISSION_FOREIGN)) {
            runMain(() -> messages.send(actor, MessageKey.LIFT_DENY_FOREIGN,
                    Arg.s("staff", view.issuer())));
            return false;
        }
        if (blocksConnection(view.measure()) && !actor.hasPermission(PERMISSION_BLOCKING)) {
            runMain(() -> messages.send(actor, MessageKey.LIFT_DENY_BLOCKING,
                    Arg.measure(view.measure())));
            return false;
        }
        return true;
    }

    /**
     * Reports whether a sanction was issued by a sender other than the named one. Ownership follows the sender recorded at issuance, not the attributed staff name: attribution under another name neither hands the sanction to that name nor takes it from the sender that issued it.
     *
     * @param view      the loaded sanction
     * @param actorName name of the sender asking to lift it
     * @return {@code true} when the foreign-lift grant is needed
     */
    static boolean foreignTo(final SanctionView view, final String actorName) {
        return !view.issuer().equals(actorName);
    }

    /** Sanctions of the acting sender read when a bulk criterion is checked for one of their own. */
    private static final int OWN_SCAN_LIMIT = 500;

    /**
     * Reports whether a sender is the subject of a sanction. A player is identified by account, which is authoritative. Any other sender, such as a panel session, has no account and is identified by name without regard to case. The console is never a subject.
     *
     * @param actor       the acting sender
     * @param view        the loaded sanction
     * @param subjectName the known name of the subject, or null when the name is not consulted
     * @return {@code true} when the sanction is imposed on the sender
     */
    public static boolean ownSanction(final CommandSender actor, final SanctionView view, final String subjectName) {
        if (actor instanceof ConsoleCommandSender) {
            return false;
        }
        if (actor instanceof Player player) {
            return player.getUniqueId().toString().equals(view.uuid());
        }
        return subjectName != null && actor.getName().equalsIgnoreCase(subjectName);
    }

    /**
     * Finds a sanction of the acting player that a bulk criterion would lift.
     *
     * @param actor     the acting sender
     * @param criterion the bulk criterion
     * @param value     the matched value
     * @return a stage yielding the identifier of such a sanction, or zero when there is none or the sender is not a player
     */
    private CompletableFuture<Long> ownAmong(final CommandSender actor, final Storage.BulkCriterion criterion,
                                             final String value) {
        if (!(actor instanceof Player player)) {
            return CompletableFuture.completedFuture(0L);
        }
        return storage.listSanctions(player.getUniqueId().toString(), OWN_SCAN_LIMIT, 0, true).thenApply(rows -> {
            for (final SanctionView v : rows) {
                final boolean liftable = v.liftedAt() == 0L && (v.active() == 1 || v.stayed() == 1 || v.suspended() == 1);
                // The comparison ignores case: one of the backends matches the criterion that way, and a wider match here only refuses more.
                final boolean matched = switch (criterion) {
                    case RULE -> value.equalsIgnoreCase(v.rule());
                    case STAFF -> value.equalsIgnoreCase(v.staff());
                    case ISSUER -> value.equalsIgnoreCase(v.issuer());
                };
                if (liftable && matched) {
                    return Long.valueOf(v.id());
                }
            }
            return Long.valueOf(0L);
        });
    }

    /** Tells a sender that the sanction is contested in a pending appeal and yields the completed stage of a refused lift. */
    private CompletableFuture<Void> held(final CommandSender actor, final long id, final long appealId) {
        runMain(() -> messages.send(actor, MessageKey.ERROR_HOLD, Arg.n("id", id), Arg.n("appeal", appealId)));
        return CompletableFuture.completedFuture(null);
    }

    /** Tells a sender that a bulk criterion reaches a sanction imposed on that sender. */
    private void denyOwn(final CommandSender actor, final long id) {
        runMain(() -> messages.send(actor, MessageKey.ERROR_OWN_SANCTION, Arg.n("id", id)));
    }

    private void preview(final CommandSender actor, final SanctionView view,
                         final ResolvedLift spec) {
        if (!spec.cascade()) {
            runMain(() -> messages.send(actor, MessageKey.LIFT_PREVIEW,
                    Arg.n("id", view.id()),
                    Arg.s("target", nameOf(view.uuid())),
                    Arg.measure(view.measure()),
                    Arg.key("kind", MessageKey.liftKindKey(spec.kind()))));
            return;
        }
        storage.chainNodes(view.id()).thenAccept(nodes -> {
            int liftable = 0;
            for (final SanctionView node : nodes) {
                if (node.liftedAt() == 0L) {
                    liftable++;
                }
            }
            final int extra = Math.max(0, liftable - 1);
            runMain(() -> {
                messages.send(actor, MessageKey.LIFT_PREVIEW,
                        Arg.n("id", view.id()),
                        Arg.s("target", nameOf(view.uuid())),
                        Arg.measure(view.measure()),
                        Arg.key("kind", MessageKey.liftKindKey(spec.kind())));
                messages.send(actor, MessageKey.LIFT_PREVIEW_CASCADE, Arg.n("count", extra));
            });
        });
    }

    // ----------------------------------------------------------------------
    // Execution
    // ----------------------------------------------------------------------

    /**
     * Lifts one sanction and applies its side effects.
     *
     * @param actor    the lifting sender
     * @param rankId   the actor's resolved rank
     * @param view     the loaded sanction
     * @param spec     the resolved lift description
     * @param now      the lift timestamp
     * @param announce whether success reporting and announcement run; the cascade path passes false for chain members and reports an aggregate instead
     */
    private void single(final CommandSender actor, final String rankId, final SanctionView view,
                        final ResolvedLift spec, final long now, final boolean announce) {
        final long probationUntil = spec.probationFor() != null
                ? now + spec.probationFor().millis() : 0L;
        storage.liftSanction(view.id(), actor.getName(), now, spec.reason(),
                        spec.kind().code(), probationUntil)
                .whenComplete((rows, err) -> runMain(() -> {
                    if (err != null) {
                        messages.send(actor, MessageKey.ERROR_ENFORCE_FAILED,
                                Arg.s("error", rootMessage(err)));
                        log.error("lift", err, "lift failed for sanction #%d", view.id());
                        return;
                    }
                    if (rows == 0) {
                        if (announce) {
                            messages.send(actor, MessageKey.LIFT_ALREADY, Arg.n("id", view.id()));
                        }
                        return;
                    }
                    reconcileUuid(UUID.fromString(view.uuid()), now, true);
                    network.publishBehaviourSync(UUID.fromString(view.uuid()));
                    if (spec.note() != null) {
                        storage.addCaseNote(view.id(), view.uuid(), actor.getName(),
                                        spec.note(), now)
                                .exceptionally(noteErr -> {
                                    log.warn("lift", "case note failed for #%d: %s",
                                            view.id(), noteErr.getMessage());
                                    return -1L;
                                });
                    }
                    if (announce) {
                        messages.send(actor, MessageKey.LIFT_SUCCESS,
                                Arg.n("id", view.id()),
                                Arg.s("target", nameOf(view.uuid())),
                                Arg.measure(view.measure()),
                                Arg.key("kind", MessageKey.liftKindKey(spec.kind())),
                                Arg.s("actor", actor.getName()));
                        if (!spec.silent()) {
                            announce(view, actor.getName(), rankId, spec.kind());
                        }
                        if (spec.notifyChannels() != null) {
                            notifications.dispatch(List.of(spec.notifyChannels()),
                                    MessageKey.NOTIFY_LIFT,
                                    Arg.s("staff", actor.getName()),
                                    Arg.rank(rankId, "by"),
                                    Arg.s("target", nameOf(view.uuid())),
                                    Arg.measure(view.measure()),
                                    Arg.n("id", view.id()),
                                    Arg.key("kind", MessageKey.liftKindKey(spec.kind())));
                        }
                    }
                    log.info("lift", "#%d %s [%s] lifted (%s) by %s",
                            view.id(), nameOf(view.uuid()), view.measure(),
                            spec.kind(), actor.getName());
                }));
    }

    /**
     * Lifts every unlifted member of the target's joinder chain under the root's kind and reason. Runs on the asynchronous continuation; joining per-member storage stages is safe on the virtual-thread scheduler.
     */
    private void cascade(final CommandSender actor, final String rankId, final SanctionView root,
                         final ResolvedLift spec, final long now) {
        storage.chainNodes(root.id()).thenAccept(nodes -> {
            final long probationUntil = spec.probationFor() != null
                    ? now + spec.probationFor().millis() : 0L;
            int lifted = 0;
            final Set<String> subjects = new HashSet<>(4);
            for (final SanctionView node : nodes) {
                // The gates are evaluated on the root only, so a member imposed on the acting sender is left in force here.
                if (node.liftedAt() != 0L || ownSanction(actor, node, nameOf(node.uuid()))) {
                    continue;
                }
                // The root was checked before the chain was read; a contested member is left as it is for the kinds a dispute blocks.
                if (spec.kind() != LiftKind.VACATE && !(actor instanceof ConsoleCommandSender)
                        && storage.pendingAppeal(node.id()).join() != 0L) {
                    continue;
                }
                final int rows = storage.liftSanction(node.id(), actor.getName(), now,
                        spec.reason(), spec.kind().code(), probationUntil).join();
                if (rows > 0) {
                    lifted++;
                    subjects.add(node.uuid());
                }
            }
            if (spec.note() != null) {
                storage.addCaseNote(root.id(), root.uuid(), actor.getName(), spec.note(), now)
                        .exceptionally(noteErr -> -1L);
            }
            final int total = lifted;
            runMain(() -> {
                for (final String uuid : subjects) {
                    reconcileUuid(UUID.fromString(uuid), now, true);
                    network.publishBehaviourSync(UUID.fromString(uuid));
                }
                messages.send(actor, MessageKey.LIFT_SUCCESS,
                        Arg.n("id", root.id()),
                        Arg.s("target", nameOf(root.uuid())),
                        Arg.measure(root.measure()),
                        Arg.key("kind", MessageKey.liftKindKey(spec.kind())),
                        Arg.s("actor", actor.getName()));
                messages.send(actor, MessageKey.LIFT_CASCADE_DONE, Arg.n("count", total));
                if (!spec.silent()) {
                    announce(root, actor.getName(), rankId, spec.kind());
                }
                log.info("lift", "chain of #%d: %d sanction(s) lifted (%s) by %s",
                        root.id(), total, spec.kind(), actor.getName());
            });
        }).exceptionally(err -> {
            runMain(() -> messages.send(actor, MessageKey.ERROR_ENFORCE_FAILED,
                    Arg.s("error", rootMessage(err))));
            return null;
        });
    }

    // ----------------------------------------------------------------------
    // Effects
    // ----------------------------------------------------------------------

    /**
     * Recomputes an online subject's behavioural state from their remaining active sanctions and reconciles concealment. A no-op for an offline subject.
     *
     * @param uuid   the subject account
     * @param now    the reference time
     * @param inform whether the behaviour-lifted notice is sent
     */
    private void reconcileUuid(final UUID uuid, final long now, final boolean inform) {
        final Player online = plugin.getServer().getPlayer(uuid);
        if (online == null) {
            return;
        }
        storage.activeBehaviours(uuid.toString(), now).whenComplete((rowsList, err) -> runMain(() -> {
            if (err != null) {
                log.error("lift", err, "behaviour reconcile failed for %s", online.getName());
                return;
            }
            behaviourManager.remove(uuid);
            for (final BehaviourRow row : rowsList) {
                behaviourManager.apply(uuid, row.behaviourMask(), row.expiresAt(), row.reason());
            }
            behaviourEffects.reconcileConcealment(online, System.currentTimeMillis());
            if (inform) {
                messages.send(online, MessageKey.BEHAVIOUR_LIFTED);
            }
        }));
    }

    /**
     * Applies the effects of a sanction that has just come into force to an online subject, whether it was reinstated or received its second signature: the behavioural state is rebuilt, and a connection-blocking sanction removes a non-shadowed subject from the server. Must run on the server main thread.
     *
     * @param view the sanction as it was read before it came into force
     * @param now  the reference time
     */
    void bringIntoForce(final SanctionView view, final long now) {
        final UUID uuid = UUID.fromString(view.uuid());
        final Player online = plugin.getServer().getPlayer(uuid);
        if (online == null) {
            return;
        }
        if (blocksConnection(view.measure()) && !Behaviour.SHADOWED.in(view.behaviourMask())) {
            final MessageKey measureKey = MessageKey.measureKey(view.measure());
            final String fallback = measureKey != null
                    ? messages.plain(online, measureKey) : view.measure();
            final String tag = messages.localeTagFor(online);
            online.kick(messages.render(tag, MessageKey.MECHANISM_KICK,
                    Arg.s("reason", view.reason() != null ? view.reason() : fallback)));
            return;
        }
        storage.activeBehaviours(uuid.toString(), now).whenComplete((rowsList, err) -> runMain(() -> {
            if (err != null) {
                log.error("lift", err, "behaviour reconcile failed for %s", online.getName());
                return;
            }
            behaviourManager.remove(uuid);
            for (final BehaviourRow row : rowsList) {
                behaviourManager.apply(uuid, row.behaviourMask(), row.expiresAt(), row.reason());
            }
            behaviourEffects.reconcileConcealment(online, System.currentTimeMillis());
        }));
    }

    private void announce(final SanctionView view, final String actor,
                          final String rankId, final LiftKind kind) {
        final BroadcastConfig policy = broadcast.get();
        if (!policy.enabled() || !policy.announceLift()) {
            return;
        }
        final String name = nameOf(view.uuid());
        for (final Player player : plugin.getServer().getOnlinePlayers()) {
            messages.send(player, MessageKey.LIFT_BROADCAST,
                    Arg.s("target", name),
                    Arg.s("staff", actor),
                    Arg.rank(rankId, "by"),
                    Arg.measure(view.measure()),
                    Arg.key("kind", MessageKey.liftKindKey(kind)));
        }
    }

    // ----------------------------------------------------------------------
    // Helpers
    // ----------------------------------------------------------------------

    private static boolean blocksConnection(final String measureName) {
        try {
            return Measure.parse(measureName).blocksConnection();
        } catch (final IllegalArgumentException unknown) {
            return false;
        }
    }

    private String nameOf(final String uuid) {
        try {
            return names.name(UUID.fromString(uuid));
        } catch (final IllegalArgumentException malformed) {
            return uuid;
        }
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