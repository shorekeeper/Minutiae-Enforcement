package org.synergyst.minutiae.command;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.synergyst.minutiae.annotation.AnnotationRegistry;
import org.synergyst.minutiae.annotation.AnnotationSpec;
import org.synergyst.minutiae.command.dsl.Args;
import org.synergyst.minutiae.command.dsl.CompleteCtx;
import org.synergyst.minutiae.command.dsl.Ctx;
import org.synergyst.minutiae.command.dsl.Node;
import org.synergyst.minutiae.command.parse.CommandParseException;
import org.synergyst.minutiae.command.parse.CommandParser;
import org.synergyst.minutiae.command.parse.CommandTokenizer;
import org.synergyst.minutiae.command.parse.ParsedCommand;
import org.synergyst.minutiae.execute.*;
import org.synergyst.minutiae.layout.LayoutRegistry;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.message.Arg;
import org.synergyst.minutiae.message.MessageKey;
import org.synergyst.minutiae.message.MessageService;
import org.synergyst.minutiae.message.ReasonData;
import org.synergyst.minutiae.name.NameService;
import org.synergyst.minutiae.rank.RankConfig;
import org.synergyst.minutiae.resolve.EvidenceLink;
import org.synergyst.minutiae.resolve.ResolveException;
import org.synergyst.minutiae.resolve.ResolvedSanction;
import org.synergyst.minutiae.resolve.SanctionResolver;
import org.synergyst.minutiae.storage.AppealView;
import org.synergyst.minutiae.storage.EvidenceRow;
import org.synergyst.minutiae.storage.SanctionState;
import org.synergyst.minutiae.storage.SanctionView;
import org.synergyst.minutiae.storage.Storage;
import org.synergyst.minutiae.time.DurationSpec;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The {@code /enforce} command.
 *
 * <p>The command exposes several forms distinguished by leading literal: {@code help} prints usage; {@code lift <id> [reason]} lifts a sanction; {@code info <id>} displays a sanction; and any other input is parsed as a sanction specification by the custom grammar, resolved against the sender's permissions, and dispatched to the executor. Parse and resolution failures are reported through the message service without side effects. Tab completion on the specification form is context-sensitive on the trailing token.
 */
public final class EnforceCommand {

    private static final String PERMISSION = "minutiae.command.enforce";
    private static final String PERMISSION_LIFT = "minutiae.command.lift";
    private static final String PERMISSION_INFO = "minutiae.command.info";
    private static final String PERMISSION_APPEAL_REVIEW = "minutiae.appeal.review";
    private static final String PERMISSION_DOCKET_ALL = "minutiae.command.docket.expunged";
    private static final String PERMISSION_APPEAL_FINAL = "minutiae.appeal.final";
    private static final String PERMISSION_APPEAL_REOPEN = "minutiae.appeal.reopen";
    private static final String PERMISSION_EVIDENCE = "minutiae.command.evidence";
    private static final String PERMISSION_COSIGN = "minutiae.command.cosign";
    private static final String PERMISSION_EVIDENCE_RESTORE = "minutiae.evidence.restore";
    private static final String PERMISSION_CONTEST = "minutiae.appeal.contest";

    /** One page of a listing together with the total it is cut from. */
    private record Page<T>(int total, List<T> rows) {
    }

    private static final DateTimeFormatter WHEN =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private final SanctionResolver resolver;
    private final SanctionExecutor executor;
    private final SanctionLift lift;
    private final Storage storage;
    private final LayoutRegistry layouts;
    private final AnnotationRegistry annotations;
    private final MessageService messages;
    private final AppealDecision appealDecision;
    private final NameService names;
    private final SpecCompleter specCompleter;
    private final RecentIds recents;
    private final LiftResolver liftResolver;
    private final RankConfig ranks;
    private final CosignService cosign;

    public EnforceCommand(final SanctionResolver resolver,
                          final SanctionExecutor executor,
                          final SanctionLift lift,
                          final Storage storage,
                          final LayoutRegistry layouts,
                          final AnnotationRegistry annotations,
                          final MessageService messages,
                          final AppealDecision appealDecision,
                          final NameService names,
                          final SpecCompleter specCompleter,
                          final RecentIds recents,
                          final RankConfig ranks,
                          final CosignService cosign) {
        this.resolver = resolver;
        this.executor = executor;
        this.lift = lift;
        this.storage = storage;
        this.layouts = layouts;
        this.annotations = annotations;
        this.messages = messages;
        this.appealDecision = appealDecision;
        this.names = names;
        this.specCompleter = specCompleter;
        this.recents = recents;
        this.liftResolver = new LiftResolver(annotations);
        this.ranks = ranks;
        this.cosign = cosign;
    }

    /**
     * Builds the command tree.
     *
     * @return the root node
     */
    /**
     * Builds the command tree.
     *
     * <p>Identifier arguments complete from the recent-identifier ring; the specification argument completes through the context-sensitive {@link SpecCompleter}. Literal branches (lift kinds, appeal verdicts) are suggested by the command framework itself and require no completer.
     *
     * @return the root node
     */
    public Node tree() {
        return Node.literal("enforce")
                .permission(PERMISSION)
                .executes(this::help)
                .then(Node.literal("help").executes(this::help))
                .then(Node.literal("lift")
                        .permission(PERMISSION_LIFT)
                        .then(Node.argument("id", Args.integer(1, Integer.MAX_VALUE))
                                .suggests(ctx -> recents.sanctionIds())
                                .executes(ctx -> doLift(ctx, LiftKind.VACATE, ""))
                                .then(liftKindBranch("vacate", LiftKind.VACATE))
                                .then(liftKindBranch("pardon", LiftKind.PARDON))
                                .then(liftKindBranch("served", LiftKind.TIME_SERVED))
                                .then(Node.argument("spec", Args.greedy())
                                        .executes(ctx -> doLift(ctx, LiftKind.VACATE, ctx.str("spec"))))))
                .then(Node.literal("unlift")
                        .permission("minutiae.lift.reinstate")
                        .then(Node.argument("id", Args.integer(1, Integer.MAX_VALUE))
                                .suggests(ctx -> recents.sanctionIds())
                                .executes(ctx -> lift.unlift(ctx.sender(), ctx.integer("id"), null))
                                .then(Node.argument("reason", Args.greedy())
                                        .executes(ctx -> lift.unlift(ctx.sender(), ctx.integer("id"),
                                                ctx.str("reason"))))))
                .then(Node.literal("liftall")
                        .permission("minutiae.lift.bulk")
                        .then(bulkBranch("rule", Storage.BulkCriterion.RULE))
                        .then(bulkBranch("staff", Storage.BulkCriterion.STAFF))
                        .then(bulkBranch("issuer", Storage.BulkCriterion.ISSUER)))
                .then(Node.literal("info")
                        .permission(PERMISSION_INFO)
                        .then(Node.argument("id", Args.integer(1, Integer.MAX_VALUE))
                                .suggests(ctx -> recents.sanctionIds())
                                .executes(this::info)))
                .then(Node.argument("spec", Args.greedy())
                        .suggests(specCompleter::complete)
                        .executes(this::execute))
                .then(Node.literal("evidence")
                        .permission(PERMISSION_EVIDENCE)
                        .then(Node.argument("id", Args.integer(1, Integer.MAX_VALUE))
                                .suggests(ctx -> recents.sanctionIds())
                                .executes(this::evidenceList)
                                .then(Node.literal("list").executes(this::evidenceList))
                                // The link is read as the remaining input: a word argument admits neither a colon nor a slash.
                                .then(Node.literal("add")
                                        .then(Node.argument("link", Args.greedy())
                                                .executes(this::evidenceAdd)))
                                .then(Node.literal("remove")
                                        .then(Node.argument("entry", Args.integer(1, Integer.MAX_VALUE))
                                                .executes(this::evidenceRemove)))
                                .then(Node.literal("restore")
                                        .permission(PERMISSION_EVIDENCE_RESTORE)
                                        .then(Node.argument("entry", Args.integer(1, Integer.MAX_VALUE))
                                                .executes(this::evidenceRestore)))
                                // The purge literal carries no grant of its own: it is admitted to the console alone, which the handler checks.
                                .then(Node.literal("purge")
                                        .then(Node.argument("entry", Args.integer(1, Integer.MAX_VALUE))
                                                .executes(this::evidencePurge)))))
                .then(Node.literal("cosign")
                        .permission(PERMISSION_COSIGN)
                        .then(Node.argument("id", Args.integer(1, Integer.MAX_VALUE))
                                .suggests(ctx -> recents.sanctionIds())
                                .executes(ctx -> cosign.sign(ctx.sender(), ctx.integer("id")))))
                .then(Node.literal("docket")
                        .permission("minutiae.command.docket")
                        .then(Node.argument("player", Args.word())
                                .suggests(this::completePlayers)
                                .executes(ctx -> docket(ctx, 1, false))
                                .then(Node.literal("all")
                                        .permission(PERMISSION_DOCKET_ALL)
                                        .executes(ctx -> docket(ctx, 1, true))
                                        .then(Node.argument("page", Args.integer(1, Integer.MAX_VALUE))
                                                .executes(ctx -> docket(ctx, ctx.integer("page"), true))))
                                .then(Node.argument("page", Args.integer(1, Integer.MAX_VALUE))
                                        .executes(ctx -> docket(ctx, ctx.integer("page"), false)))))
                .then(Node.literal("contest")
                        .permission(PERMISSION_CONTEST)
                        .then(Node.argument("id", Args.integer(1, Integer.MAX_VALUE))
                                .suggests(ctx -> recents.sanctionIds())
                                // The ground literal binds before the greedy text, so the plain form is a claim on the merits.
                                .then(Node.literal("ultra-vires")
                                        .then(Node.argument("text", Args.greedy())
                                                .executes(ctx -> contest(ctx,
                                                        org.synergyst.minutiae.storage.AppealGround.ULTRA_VIRES))))
                                .then(Node.argument("text", Args.greedy())
                                        .executes(ctx -> contest(ctx,
                                                org.synergyst.minutiae.storage.AppealGround.MERITS)))))
                .then(Node.literal("reopen")
                        .permission(PERMISSION_APPEAL_REOPEN)
                        .then(Node.argument("id", Args.integer(1, Integer.MAX_VALUE))
                                .suggests(ctx -> recents.sanctionIds())
                                .executes(ctx -> appealDecision.reopen(ctx.sender(), ctx.integer("id"), null))
                                .then(Node.argument("reason", Args.greedy())
                                        .executes(ctx -> appealDecision.reopen(ctx.sender(),
                                                ctx.integer("id"), ctx.str("reason"))))))
                .then(Node.literal("appeals")
                        .permission(PERMISSION_APPEAL_REVIEW)
                        .executes(ctx -> appeals(ctx, 1))
                        .then(Node.argument("page", Args.integer(1, Integer.MAX_VALUE))
                                .executes(ctx -> appeals(ctx, ctx.integer("page")))))
                .then(Node.literal("appeal")
                        .permission(PERMISSION_APPEAL_REVIEW)
                        .then(Node.argument("id", Args.integer(1, Integer.MAX_VALUE))
                                .suggests(ctx -> recents.appealIds())
                                .then(Node.literal("accept")
                                        .executes(ctx -> decide(ctx, "ACCEPTED", null))
                                        .then(Node.argument("reason", Args.greedy())
                                                .executes(ctx -> decide(ctx, "ACCEPTED", ctx.str("reason")))))
                                .then(Node.literal("deny")
                                        .executes(ctx -> decide(ctx, "DENIED", null))
                                        .then(Node.argument("reason", Args.greedy())
                                                .executes(ctx -> decide(ctx, "DENIED", ctx.str("reason"))))
                                        .then(Node.literal("final")
                                                .permission(PERMISSION_APPEAL_FINAL)
                                                .executes(ctx -> decideFinal(ctx, null))
                                                .then(Node.argument("reason", Args.greedy())
                                                        .executes(ctx -> decideFinal(ctx, ctx.str("reason"))))))));
    }

    // ----------------------------------------------------------------------
    // Sanction issuance
    // ----------------------------------------------------------------------

    private void execute(final Ctx ctx) {
        final ParsedCommand parsed;
        try {
            parsed = CommandParser.parse(CommandTokenizer.tokenize(ctx.str("spec")));
        } catch (final CommandParseException e) {
            if (e.hasKey()) {
                messages.send(ctx.sender(), e.key(), e.args());
            } else {
                messages.send(ctx.sender(), MessageKey.ERROR_PARSE, Arg.s("error", e.getMessage()));
            }
            return;
        }
        final ResolvedSanction resolved;
        try {
            resolved = resolver.resolve(parsed, perm -> ctx.sender().hasPermission(perm));
        } catch (final ResolveException e) {
            if (e.hasKey()) {
                messages.send(ctx.sender(), e.key(), e.args());
            } else {
                messages.send(ctx.sender(), MessageKey.ERROR_RESOLVE, Arg.s("error", e.getMessage()));
            }
            return;
        }
        executor.execute(resolved, ctx.sender());
    }

    // ----------------------------------------------------------------------
    // Lift
    // ----------------------------------------------------------------------

    /**
     * Parses the lift remainder through the lift resolver and dispatches. Resolver failures render through their keys; a raw-string failure falls back to the generic resolve error.
     */
    private void doLift(final Ctx ctx, final LiftKind kind, final String remainder) {
        final ResolvedLift resolved;
        try {
            resolved = liftResolver.resolve(kind, remainder,
                    perm -> ctx.sender().hasPermission(perm));
        } catch (final ResolveException e) {
            if (e.hasKey()) {
                messages.send(ctx.sender(), e.key(), e.args());
            } else {
                messages.send(ctx.sender(), MessageKey.ERROR_RESOLVE, Arg.s("error", e.getMessage()));
            }
            return;
        }
        lift.lift(ctx.sender(), ctx.integer("id"), resolved);
    }

    /**
     * Builds one lift-kind branch: {@code <kind>} and {@code <kind> <spec>}. Kind literals bind before the greedy spec argument by the framework's literal-first resolution, so the bare form defaults to vacate.
     */
    private Node liftKindBranch(final String literal, final LiftKind kind) {
        return Node.literal(literal)
                .executes(ctx -> doLift(ctx, kind, ""))
                .then(Node.argument("spec", Args.greedy())
                        .executes(ctx -> doLift(ctx, kind, ctx.str("spec"))));
    }

    /**
     * Builds one bulk-lift branch. The bare form previews the affected count; execution requires the explicit {@code confirm} literal, with an optional trailing reason. The two-step shape is deliberate: a bulk lift is irreversible at scale and must never fire from a mistyped value.
     */
    private Node bulkBranch(final String literal, final Storage.BulkCriterion criterion) {
        return Node.literal(literal)
                .then(Node.argument("value", Args.word())
                        .executes(ctx -> lift.previewBulk(ctx.sender(), criterion, ctx.str("value")))
                        .then(Node.literal("confirm")
                                .executes(ctx -> lift.bulkLift(ctx.sender(), criterion,
                                        ctx.str("value"), null))
                                .then(Node.argument("reason", Args.greedy())
                                        .executes(ctx -> lift.bulkLift(ctx.sender(), criterion,
                                                ctx.str("value"), ctx.str("reason"))))));
    }

    // ----------------------------------------------------------------------
    // Info
    // ----------------------------------------------------------------------

    private void info(final Ctx ctx) {
        final long id = ctx.integer("id");
        final CommandSender to = ctx.sender();
        storage.findSanction(id).thenAccept(view -> {
            if (view == null) {
                messages.send(to, MessageKey.LIFT_NOT_FOUND, Arg.n("id", id));
                return;
            }
            renderInfo(to, view);
        });
    }

    private void renderInfo(final CommandSender to, final SanctionView v) {
        messages.send(to, MessageKey.INFO_HEADER, Arg.n("id", v.id()));
        messages.send(to, MessageKey.LINE_TARGET, Arg.s("target", nameOf(v.uuid())));
        messages.send(to, MessageKey.LINE_MEASURE, Arg.measure(v.measure()));
        messages.send(to, MessageKey.LINE_RULE, Arg.s("rule", v.rule() != null ? v.rule() : "-"));
        messages.send(to, MessageKey.LINE_REASON, Arg.reason(reasonData(to, v)));
        messages.send(to, MessageKey.LINE_DURATION, Arg.s("duration", durationOf(to, v)));
        messages.send(to, MessageKey.INFO_STATUS, Arg.s("status", statusOf(to, v)));
        messages.send(to, MessageKey.INFO_STAFF, Arg.s("staff", v.staff()));
        if (v.cosignBy() != null && !v.cosignBy().isEmpty()) {
            messages.send(to, MessageKey.INFO_COSIGN, Arg.s("actor", v.cosignBy()));
        }
        if (v.parentId() != 0L) {
            messages.send(to, MessageKey.DOCKET_WOVEN, Arg.n("parent", v.parentId()));
        }
    }

    private ReasonData reasonData(final CommandSender to, final SanctionView v) {
        return new ReasonData(
                v.reason(),
                v.measure(),
                v.rule() != null ? v.rule() : "-",
                durationOf(to, v),
                v.staff(),
                WHEN.format(Instant.ofEpochMilli(v.issuedAt())));
    }

    private String durationOf(final CommandSender to, final SanctionView v) {
        final Measure measure;
        try {
            measure = Measure.parse(v.measure());
        } catch (final IllegalArgumentException e) {
            return messages.plain(to, MessageKey.DURATION_NONE);
        }
        if (measure.temporal() == Measure.Temporal.INSTANTANEOUS) {
            return messages.plain(to, MessageKey.DURATION_NONE);
        }
        if (v.expiresAt() == 0L) {
            return messages.plain(to, MessageKey.DURATION_PERMANENT);
        }
        final long remaining = v.expiresAt() - System.currentTimeMillis();
        if (remaining <= 0L) {
            return messages.plain(to, MessageKey.DURATION_EXPIRED);
        }
        return messages.durationText(messages.localeTagFor(to), new DurationSpec(remaining, false));
    }

    /**
     * Renders the lifecycle state of a sanction in the recipient's locale. The state is derived through {@link SanctionState} rather than read from the persisted flag, so a sanction past its expiry reads as expired even before the sweep clears the flag.
     */
    private String statusOf(final CommandSender to, final SanctionView v) {
        return switch (SanctionState.of(v, System.currentTimeMillis())) {
            case LIFTED -> messages.plain(to, MessageKey.STATUS_LIFTED,
                    Arg.s("actor", v.liftedBy() != null ? v.liftedBy() : "?"),
                    Arg.key("kind", MessageKey.liftKindKey(LiftKind.fromCode(v.liftKind()))));
            case ACTIVE -> messages.plain(to, MessageKey.STATUS_ACTIVE);
            case STAYED -> messages.plain(to, MessageKey.STATUS_STAYED);
            case SUSPENDED -> messages.plain(to, MessageKey.STATUS_SUSPENDED);
            case UNSIGNED -> messages.plain(to, MessageKey.STATUS_UNSIGNED);
            case EXPIRED -> messages.plain(to, MessageKey.STATUS_EXPIRED);
            case INACTIVE -> messages.plain(to, MessageKey.STATUS_INACTIVE);
        };
    }

    private String nameOf(final String uuid) {
        try {
            return names.name(UUID.fromString(uuid));
        } catch (final IllegalArgumentException malformed) {
            return uuid;
        }
    }

    private void docket(final Ctx ctx, final int page, final boolean all) {
        final String name = ctx.str("player");
        final CommandSender to = ctx.sender();
        names.resolveAccount(name).thenAccept(account -> {
            if (account == null) {
                messages.send(to, MessageKey.DOCKET_UNKNOWN, Arg.s("player", name));
                return;
            }
            renderDocket(to, name, account.toString(), page, all);
        });
    }

    private void renderDocket(final CommandSender to, final String name, final String uuid,
                              final int page, final boolean all) {
        final int perPage = 8;
        final int offset = (page - 1) * perPage;

        storage.countSanctions(uuid, all)
                .thenCombine(storage.listSanctions(uuid, perPage, offset, all),
                        (count, list) -> new Page<SanctionView>(count, list))
                .thenAccept(found -> {
                    final int total = found.total();
                    final List<SanctionView> rows = found.rows();
                    final int pages = Math.max(1, (total + perPage - 1) / perPage);

                    messages.send(to, MessageKey.DOCKET_HEADER,
                            Arg.s("player", name), Arg.n("total", total),
                            Arg.n("page", page), Arg.n("pages", pages));
                    if (rows.isEmpty()) {
                        messages.send(to, MessageKey.DOCKET_EMPTY);
                        return;
                    }
                    for (final SanctionView v : rows) {
                        messages.send(to, MessageKey.DOCKET_ENTRY,
                                Arg.n("id", v.id()),
                                Arg.measure(v.measure()),
                                Arg.s("rule", v.rule() != null ? v.rule() : "-"),
                                Arg.s("status", statusOf(to, v)),
                                Arg.reason(reasonData(to, v)));
                        if (v.parentId() != 0L) {
                            messages.send(to, MessageKey.DOCKET_WOVEN, Arg.n("parent", v.parentId()));
                        }
                    }
                });
    }

    private void appeals(final Ctx ctx, final int page) {
        final CommandSender to = ctx.sender();
        final int perPage = 8;
        final int offset = (page - 1) * perPage;
        storage.countPendingAppeals()
                .thenCombine(storage.listPendingAppeals(perPage, offset),
                        (count, list) -> new Page<AppealView>(count, list))
                .thenAccept(found -> {
                    final int total = found.total();
                    final List<AppealView> rows = found.rows();
                    final int pages = Math.max(1, (total + perPage - 1) / perPage);
                    messages.send(to, MessageKey.APPEALS_HEADER,
                            Arg.n("total", total), Arg.n("page", page), Arg.n("pages", pages));
                    if (rows.isEmpty()) {
                        messages.send(to, MessageKey.APPEALS_EMPTY);
                        return;
                    }
                    for (final AppealView a : rows) {
                        messages.send(to, MessageKey.APPEALS_ENTRY,
                                Arg.n("appeal", a.id()), Arg.n("id", a.banId()),
                                Arg.s("appellant", a.appellant()), Arg.s("text", a.text()));
                    }
                });
    }

    /**
     * Hands an appeal verdict to the decision path shared with the web panel, so both entry points apply identical guards, notifications, and lift semantics.
     */
    private void decide(final Ctx ctx, final String status, final String reason) {
        appealDecision.decide(ctx.sender(), ctx.integer("id"), "ACCEPTED".equals(status), reason);
    }

    /**
     * Denies an appeal and closes its sanction to further appeal regardless of the round limit.
     */
    private void decideFinal(final Ctx ctx, final String reason) {
        appealDecision.decide(ctx.sender(), ctx.integer("id"), false, true, reason);
    }

    // ----------------------------------------------------------------------
    // Evidence
    // ----------------------------------------------------------------------

    private void evidenceList(final Ctx ctx) {
        final long id = ctx.integer("id");
        final CommandSender to = ctx.sender();
        storage.listAllEvidence(id).thenAccept(rows -> {
            messages.send(to, MessageKey.EVIDENCE_HEADER, Arg.n("id", id),
                    Arg.n("count", rows.stream().filter(EvidenceRow::onFile).count()));
            if (rows.isEmpty()) {
                messages.send(to, MessageKey.EVIDENCE_EMPTY);
                return;
            }
            for (final EvidenceRow row : rows) {
                // A removed record stays listed, so its number can be named when it is restored; its link is shown without the click action.
                if (!row.onFile()) {
                    messages.send(to, MessageKey.EVIDENCE_ENTRY_REMOVED,
                            Arg.n("evidence", row.id()),
                            Arg.s("type", row.type().isEmpty() ? "-" : row.type()),
                            Arg.c("url", net.kyori.adventure.text.Component.text(row.url(),
                                    net.kyori.adventure.text.format.NamedTextColor.DARK_GRAY)),
                            Arg.s("actor", row.removedBy() == null ? "-" : row.removedBy()),
                            Arg.s("when", WHEN.format(Instant.ofEpochMilli(row.removedAt()))));
                    continue;
                }
                // The link travels as a component: a scalar argument is stripped of ampersands, which would corrupt a query string, and a component can open the link on click.
                messages.send(to, MessageKey.EVIDENCE_ENTRY,
                        Arg.n("evidence", row.id()),
                        Arg.s("type", row.type().isEmpty() ? "-" : row.type()),
                        Arg.c("url", net.kyori.adventure.text.Component.text(row.url(),
                                        net.kyori.adventure.text.format.NamedTextColor.AQUA)
                                .clickEvent(net.kyori.adventure.text.event.ClickEvent.openUrl(row.url()))),
                        Arg.s("actor", row.addedBy()),
                        Arg.s("when", WHEN.format(Instant.ofEpochMilli(row.ts()))));
            }
        });
    }

    private void evidenceAdd(final Ctx ctx) {
        final long id = ctx.integer("id");
        final CommandSender to = ctx.sender();
        // The remaining input is a link and an optional kind label; anything after the label is a mistake rather than something to drop silently.
        final String[] parts = ctx.str("link").trim().split("\\s+", 3);
        final String url = EvidenceLink.url(parts[0]);
        final String type = EvidenceLink.type(parts.length > 1 ? parts[1] : null);
        if (parts.length > 2 || url == null || type == null) {
            messages.send(to, MessageKey.EVIDENCE_INVALID, Arg.s("value", ctx.str("link")));
            return;
        }
        // The author's rank is kept with the record: it later decides who may remove it, and the author need not be online then.
        final String rank = ranks.resolve(to);
        ownRecord(to, id).thenCompose(own -> own
                ? java.util.concurrent.CompletableFuture.<Long>completedFuture(null)
                : storage.addEvidence(id, url, type, to.getName(), rank, System.currentTimeMillis())).whenComplete((evidenceId, err) -> {
            if (err != null) {
                messages.send(to, MessageKey.ERROR_COMMAND, Arg.s("error", String.valueOf(err.getMessage())));
                return;
            }
            // A null identifier is the refusal already reported.
            if (evidenceId == null) {
                return;
            }
            if (evidenceId <= 0L) {
                messages.send(to, MessageKey.LIFT_NOT_FOUND, Arg.n("id", id));
                return;
            }
            messages.send(to, MessageKey.EVIDENCE_ADDED, Arg.n("id", id), Arg.n("evidence", evidenceId));
        });
    }

    private void evidenceRemove(final Ctx ctx) {
        final long id = ctx.integer("id");
        final long entry = ctx.integer("entry");
        final CommandSender to = ctx.sender();
        // Grants and rank are read here, on the calling thread: they inspect live permissions, and the decision below is taken on a storage thread.
        final boolean own = to.hasPermission(EvidenceRemoval.PERMISSION_OWN);
        final boolean foreign = to.hasPermission(EvidenceRemoval.PERMISSION_FOREIGN);
        final String rank = ranks.resolve(to);
        disputedRecord(to, id).thenCompose(refused -> refused
                ? java.util.concurrent.CompletableFuture.<List<EvidenceRow>>completedFuture(null)
                : storage.listEvidence(id)).thenCompose(rows -> {
            // A null listing is the refusal already reported.
            if (rows == null) {
                return java.util.concurrent.CompletableFuture.<Void>completedFuture(null);
            }
            final EvidenceRow row = rows.stream().filter(r -> r.id() == entry).findFirst().orElse(null);
            if (row == null) {
                messages.send(to, MessageKey.EVIDENCE_NOT_FOUND, Arg.n("id", id), Arg.n("evidence", entry));
                return java.util.concurrent.CompletableFuture.<Void>completedFuture(null);
            }
            final MessageKey refusal = switch (EvidenceRemoval.decide(row, to.getName(), rank, own, foreign, ranks)) {
                case ALLOWED -> null;
                case OWN_GRANT_MISSING -> MessageKey.EVIDENCE_DENY_OWN;
                case FOREIGN_GRANT_MISSING -> MessageKey.EVIDENCE_DENY_FOREIGN;
                case OUTRANKED -> MessageKey.EVIDENCE_DENY_RANK;
            };
            if (refusal != null) {
                messages.send(to, refusal, Arg.s("actor", row.addedBy()), Arg.rank(row.addedRank()));
                return java.util.concurrent.CompletableFuture.<Void>completedFuture(null);
            }
            return storage.removeEvidence(id, entry, to.getName(), System.currentTimeMillis()).thenAccept(removed ->
                    messages.send(to, removed > 0 ? MessageKey.EVIDENCE_REMOVED : MessageKey.EVIDENCE_NOT_FOUND,
                            Arg.n("id", id), Arg.n("evidence", entry)));
        }).exceptionally(err -> {
            messages.send(to, MessageKey.ERROR_COMMAND, Arg.s("error", String.valueOf(err.getMessage())));
            return null;
        });
    }

    /**
     * Refuses a change of the evidence of a sanction imposed on the sender. The file of a case is not shaped by its subject in either direction: a removal would withdraw what the sanction rests on, and an addition would satisfy an evidence demand on the issuer's behalf. Rank and grants are not consulted. An unknown sanction is not refused here; the operation reports it.
     *
     * @param to the acting sender
     * @param id the sanction identifier
     * @return a stage yielding {@code true} when the change was refused and the refusal reported
     */
    private java.util.concurrent.CompletableFuture<Boolean> ownRecord(final CommandSender to, final long id) {
        return storage.findSanction(id).thenApply(view -> {
            if (view == null || !SanctionLift.ownSanction(to, view, nameOf(view.uuid()))) {
                return Boolean.FALSE;
            }
            messages.send(to, MessageKey.ERROR_OWN_SANCTION, Arg.n("id", id));
            return Boolean.TRUE;
        });
    }

    private void evidenceRestore(final Ctx ctx) {
        final long id = ctx.integer("id");
        final long entry = ctx.integer("entry");
        final CommandSender to = ctx.sender();
        ownRecord(to, id).thenCompose(refused -> refused
                ? java.util.concurrent.CompletableFuture.<Integer>completedFuture(null)
                : storage.restoreEvidence(id, entry, to.getName(), System.currentTimeMillis())).whenComplete((rows, err) -> {
            if (err != null) {
                messages.send(to, MessageKey.ERROR_COMMAND, Arg.s("error", String.valueOf(err.getMessage())));
                return;
            }
            // A null count is the refusal already reported.
            if (rows == null) {
                return;
            }
            messages.send(to, rows > 0 ? MessageKey.EVIDENCE_RESTORED : MessageKey.EVIDENCE_NOT_FOUND,
                    Arg.n("id", id), Arg.n("evidence", entry));
        });
    }

    private void evidencePurge(final Ctx ctx) {
        final long id = ctx.integer("id");
        final long entry = ctx.integer("entry");
        final CommandSender to = ctx.sender();
        // A purge erases part of the record for good, so it is left to the console: the one sender no in-game grant produces.
        if (!(to instanceof org.bukkit.command.ConsoleCommandSender)) {
            messages.send(to, MessageKey.EVIDENCE_PURGE_CONSOLE);
            return;
        }
        storage.purgeEvidence(id, entry, to.getName(), System.currentTimeMillis()).whenComplete((rows, err) -> {
            if (err != null) {
                messages.send(to, MessageKey.ERROR_COMMAND, Arg.s("error", String.valueOf(err.getMessage())));
                return;
            }
            messages.send(to, rows > 0 ? MessageKey.EVIDENCE_PURGED : MessageKey.EVIDENCE_NOT_FOUND,
                    Arg.n("id", id), Arg.n("evidence", entry));
        });
    }

    /**
     * Files the claim of a staff member against a sanction through the decision path, which reports the outcome, and records the case for identifier completion.
     */
    private void contest(final Ctx ctx, final org.synergyst.minutiae.storage.AppealGround ground) {
        appealDecision.contest(ctx.sender(), ctx.integer("id"), ground, ctx.str("text")).thenAccept(appealId -> {
            if (appealId > 0L) {
                recents.recordAppeal(appealId, null);
            }
        });
    }

    /**
     * Refuses the removal of evidence from a sanction imposed on the sender, or from one contested in a pending appeal. The file of a contested sanction is kept as it stood when the appeal was filed; adding to it and restoring a removed record stay open, since each is visible by its timestamp. The console is exempt from the second refusal.
     *
     * @param to the acting sender
     * @param id the sanction identifier
     * @return a stage yielding {@code true} when the removal was refused and the refusal reported
     */
    private java.util.concurrent.CompletableFuture<Boolean> disputedRecord(final CommandSender to, final long id) {
        return ownRecord(to, id).thenCompose(refused -> {
            if (refused || to instanceof org.bukkit.command.ConsoleCommandSender) {
                return java.util.concurrent.CompletableFuture.completedFuture(refused);
            }
            return storage.pendingAppeal(id).thenApply(pending -> {
                if (pending == 0L) {
                    return Boolean.FALSE;
                }
                messages.send(to, MessageKey.ERROR_HOLD, Arg.n("id", id), Arg.n("appeal", pending));
                return Boolean.TRUE;
            });
        });
    }

    private List<String> completePlayers(final CompleteCtx ctx) {
        final List<String> names = new ArrayList<>();
        for (final Player p : Bukkit.getOnlinePlayers()) {
            names.add(p.getName());
        }
        return names;
    }

    // ----------------------------------------------------------------------
    // Help and completion
    // ----------------------------------------------------------------------

    private void help(final Ctx ctx) {
        messages.send(ctx.sender(), MessageKey.ENFORCE_HELP,
                Arg.s("measures", measureList()),
                Arg.s("layouts", String.join(", ", layouts.keys())));
    }

    /*
    private List<String> complete(final CompleteCtx ctx) {

        final String p = ctx.partial();
        final List<String> out = new ArrayList<>(32);

        if (p.startsWith("::")) {
            for (final String key : layouts.keys()) {
                out.add("::" + key);
            }
            return out;
        }
        if (p.startsWith("@") || p.startsWith("!@")) {
            final int paren = p.indexOf('(');
            if (paren >= 0) {
                final String prefix = p.substring(0, paren);
                final String bare = prefix.startsWith("!@") ? prefix.substring(2) : prefix.substring(1);
                if (bare.equals("measure") || bare.equals("commute")) {
                    for (final Measure m : Measure.values()) {
                        out.add(prefix + "(" + m.name() + ")");
                    }
                }
                return out;
            }
            final String sigil = p.startsWith("!@") ? "!@" : "@";
            for (final AnnotationSpec spec : annotations.catalog().all()) {
                out.add(sigil + spec.name());
            }
            return out;
        }
        for (final Player player : Bukkit.getOnlinePlayers()) {
            out.add(player.getName());
        }
        return out;
    }
    */

    private String measureList() {
        final StringBuilder sb = new StringBuilder();
        for (final Measure m : Measure.values()) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(m.name());
        }
        return sb.toString();
    }
}