package org.synergyst.minutiae.command;

import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.synergyst.minutiae.command.dsl.Args;
import org.synergyst.minutiae.command.dsl.Ctx;
import org.synergyst.minutiae.command.dsl.Node;
import org.synergyst.minutiae.execute.AppealConfig;
import org.synergyst.minutiae.message.Arg;
import org.synergyst.minutiae.message.MessageKey;
import org.synergyst.minutiae.message.MessageService;
import org.synergyst.minutiae.notify.NotificationService;
import org.synergyst.minutiae.storage.AppealFiling;
import org.synergyst.minutiae.storage.AppealGround;
import org.synergyst.minutiae.storage.AppealView;
import org.synergyst.minutiae.storage.FilingResult;
import org.synergyst.minutiae.storage.PartyRole;
import org.synergyst.minutiae.storage.Storage;
import org.synergyst.minutiae.time.DurationSpec;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * The {@code /appeal} command, by which a sanctioned player contests a sanction.
 *
 * <p>A claim is filed on one of two grounds. The plain form contests the sanction on its merits; the {@code ultra-vires} form contests the authority behind it. Submission is gated on the target sanction and on its current appeal round. The sanction must belong to the invoking player, must not be lifted, and must be marked appealable. A provisional hold that no amendment has confirmed admits a claim about authority only: its merits are decided by the amendment that confirms it.
 *
 * <p>Within the round the limits count the claims of the player alone, on either ground: the number of cases the player is a party of must be below the configured limit, and the configured interval must have passed since the latest denial of one. A case a staff member opened is neither counted nor a bar; while it is pending, the claim of the player enters it instead of opening a second case.
 *
 * <p>A successful submission notifies reviewing staff through the notification service. Storage callbacks deliver their user-facing replies directly, in the same manner as the diagnostic and enforcement command trees.
 *
 * <p>The identifier argument completes from the recent-identifier ring, narrowed to sanctions whose subject is the invoking player, so a player sees only identifiers that could plausibly be theirs. A successful submission records the appeal identifier into the ring for staff-side review completion.
 */
public final class AppealCommand {

    private static final String PERMISSION = "minutiae.appeal.submit";

    /** Literal that selects the ground of authority; the plain form selects the merits. */
    private static final String AUTHORITY_LITERAL = "ultra-vires";

    private final Storage storage;
    private final MessageService messages;
    private final NotificationService notifications;
    private final RecentIds recents;
    private final Supplier<AppealConfig> limits;
    private final JavaPlugin plugin;

    /**
     * Creates the command.
     *
     * @param storage       persistence backend
     * @param messages      localisation service
     * @param notifications staff notification service
     * @param recents       recent-identifier ring
     * @param limits        appeal limits
     * @param plugin        owning plugin
     */
    public AppealCommand(final Storage storage,
                         final MessageService messages,
                         final NotificationService notifications,
                         final RecentIds recents,
                         final Supplier<AppealConfig> limits,
                         final JavaPlugin plugin) {
        this.storage = storage;
        this.messages = messages;
        this.notifications = notifications;
        this.recents = recents;
        this.limits = limits;
        this.plugin = plugin;
    }

    /**
     * Builds the command tree.
     *
     * @return the root node
     */
    public Node tree() {
        // The ground literal binds before the greedy text by the framework's literal-first resolution, so the plain form stays a claim on the merits.
        return Node.literal("appeal")
                .permission(PERMISSION)
                .then(Node.argument("id", Args.integer(1, Integer.MAX_VALUE))
                        .suggests(ctx -> ctx.sender() instanceof Player player
                                ? recents.sanctionIdsOf(player.getUniqueId())
                                : List.of())
                        .then(Node.literal(AUTHORITY_LITERAL)
                                .then(Node.argument("text", Args.greedy())
                                        .executes(ctx -> submit(ctx, AppealGround.ULTRA_VIRES))))
                        .then(Node.argument("text", Args.greedy())
                                .executes(ctx -> submit(ctx, AppealGround.MERITS))));
    }

    private void submit(final Ctx ctx, final AppealGround ground) {
        if (!(ctx.sender() instanceof Player player)) {
            messages.send(ctx.sender(), MessageKey.APPEAL_PLAYER_ONLY);
            return;
        }
        final long id = ctx.integer("id");
        final String text = ctx.str("text");
        final String uuid = player.getUniqueId().toString();

        storage.findSanction(id).thenCompose(view -> {
            if (view == null) {
                messages.send(player, MessageKey.LIFT_NOT_FOUND, Arg.n("id", id));
                return done();
            }
            if (!view.uuid().equals(uuid)) {
                messages.send(player, MessageKey.APPEAL_NOT_YOURS);
                return done();
            }
            if (view.liftedAt() != 0L) {
                messages.send(player, MessageKey.APPEAL_ALREADY_LIFTED);
                return done();
            }
            if (view.appealable() != 1) {
                messages.send(player, MessageKey.APPEAL_NOT_APPEALABLE);
                return done();
            }
            // A hold precedes the decision, so there is no decision whose substance could be contested yet; whether the hold could be imposed at all can be.
            if (view.provisional() == 1 && ground != AppealGround.ULTRA_VIRES) {
                messages.send(player, MessageKey.APPEAL_PROVISIONAL, Arg.n("id", id));
                return done();
            }
            return storage.appealRound(id).thenCompose(round -> admit(player, id, text, ground, round));
        }).exceptionally(err -> {
            messages.send(player, MessageKey.ERROR_COMMAND, Arg.s("error", String.valueOf(err.getMessage())));
            return null;
        });
    }

    /** Applies the round limits and, when they admit the claim, files it. */
    private CompletableFuture<Void> admit(final Player player, final long id, final String text,
                                          final AppealGround ground, final List<AppealView> round) {
        final long now = System.currentTimeMillis();
        // One snapshot serves the whole admission, so the count limit and the retry interval belong to the same configuration across a reload.
        final AppealConfig policy = limits.get();
        int filed = 0;
        long deniedAt = 0L;
        for (final AppealView prior : round) {
            // A case the subject is no party of was filed by staff: it is not counted, and while it is pending the claim enters it.
            if (!prior.subjectFiled()) {
                continue;
            }
            if ("PENDING".equals(prior.status())) {
                messages.send(player, MessageKey.APPEAL_DUPLICATE, Arg.n("id", id));
                return done();
            }
            filed++;
            if ("DENIED".equals(prior.status())) {
                deniedAt = Math.max(deniedAt, prior.decidedAt());
            }
        }
        if (filed >= policy.maxPerSanction()) {
            messages.send(player, MessageKey.APPEAL_EXHAUSTED, Arg.n("id", id));
            return done();
        }
        final long wait = deniedAt + policy.retryAfterMs() - now;
        if (deniedAt != 0L && wait > 0L) {
            // Rounded up to a whole second so the remaining time never renders as zero.
            final DurationSpec remaining = new DurationSpec((wait + 999L) / 1000L * 1000L, false);
            messages.send(player, MessageKey.APPEAL_TOO_SOON, Arg.n("id", id),
                    Arg.s("duration", messages.durationText(messages.localeTagFor(player), remaining)));
            return done();
        }
        final AppealFiling filing = new AppealFiling(id, player.getUniqueId().toString(), player.getName(),
                PartyRole.SUBJECT, ground, text, now);
        return storage.fileAppeal(filing).thenAccept(result -> {
            // A duplicate means a concurrent submission of the same player won the pending guard.
            if (result.outcome() == FilingResult.Outcome.DUPLICATE) {
                messages.send(player, MessageKey.APPEAL_DUPLICATE, Arg.n("id", id));
                return;
            }
            recents.recordAppeal(result.appealId(), player.getUniqueId());
            messages.send(player, result.outcome() == FilingResult.Outcome.OPENED
                            ? MessageKey.APPEAL_SUBMITTED : MessageKey.APPEAL_JOINED,
                    Arg.n("id", id), Arg.n("appeal", result.appealId()));
            notifications.dispatch(List.of(), MessageKey.NOTIFY_APPEAL,
                    Arg.s("player", player.getName()),
                    Arg.n("id", id),
                    Arg.n("appeal", result.appealId()),
                    Arg.s("text", text));
        });
    }

    private static CompletableFuture<Void> done() {
        return CompletableFuture.completedFuture(null);
    }
}