package org.synergyst.minutiae.command;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.synergyst.minutiae.annotation.AnnotationRegistry;
import org.synergyst.minutiae.annotation.AnnotationSpec;
import org.synergyst.minutiae.command.dsl.Args;
import org.synergyst.minutiae.command.dsl.Ctx;
import org.synergyst.minutiae.command.dsl.Node;
import org.synergyst.minutiae.fingerprint.FingerprintService;
import org.synergyst.minutiae.fingerprint.Session;
import org.synergyst.minutiae.fingerprint.SignalCollector;
import org.synergyst.minutiae.fingerprint.SignalType;
import org.synergyst.minutiae.layout.Layout;
import org.synergyst.minutiae.layout.LayoutRegistry;
import org.synergyst.minutiae.annotation.RawAnnotation;
import org.synergyst.minutiae.lifecycle.ReloadManager;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.message.Arg;
import org.synergyst.minutiae.message.MessageKey;
import org.synergyst.minutiae.message.MessageService;
import org.synergyst.minutiae.message.Ph;
import org.synergyst.minutiae.name.NameService;
import org.synergyst.minutiae.preference.PreferenceService;
import org.synergyst.minutiae.rule.RuleRegistry;
import org.synergyst.minutiae.storage.RetentionConfig;
import org.synergyst.minutiae.storage.Storage;
import org.synergyst.minutiae.time.DurationSpec;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Diagnostic command tree exposing subsystem state.
 *
 * <p>Root literal {@code me-ban} with subcommands for storage liveness, rule,
 * layout, annotation, and fingerprint inspection. Every subcommand is
 * permission-gated and renders its output through the message service, so
 * diagnostic text is localisable and configurable alongside enforcement text.
 * Storage and fingerprint probes are asynchronous; their results are delivered
 * on completion.
 */
public final class DiagnosticCommand {

    private static final String PERMISSION_PING = "minutiae.command.ping";
    private static final String PERMISSION_RULES = "minutiae.command.rules";
    private static final String PERMISSION_LAYOUTS = "minutiae.command.layouts";
    private static final String PERMISSION_ANNOTATIONS = "minutiae.command.annotations";
    private static final String PERMISSION_FINGERPRINT = "minutiae.command.fingerprint";
    private static final String PERMISSION_ADJUDICATE = "minutiae.fingerprint.adjudicate";

    private final Storage storage;
    private final RuleRegistry rules;
    private final LayoutRegistry layouts;
    private final AnnotationRegistry annotations;
    private final FingerprintService fingerprint;
    private final MessageService messages;
    private final ReloadManager reloads;
    private final JavaPlugin plugin;

    private static final String PERMISSION_VERBOSE = "minutiae.command.verbose";

    private final PreferenceService preferences;
    private final RetentionConfig retention;
    private final NameService names;

    public DiagnosticCommand(final Storage storage,
                             final RuleRegistry rules,
                             final LayoutRegistry layouts,
                             final AnnotationRegistry annotations,
                             final FingerprintService fingerprint,
                             final MessageService messages,
                             final PreferenceService preferences,
                             final RetentionConfig retention,
                             final NameService names,
                             final ReloadManager reloads,
                             final JavaPlugin plugin) {
        this.storage = storage;
        this.rules = rules;
        this.layouts = layouts;
        this.annotations = annotations;
        this.fingerprint = fingerprint;
        this.messages = messages;
        this.preferences = preferences;
        this.retention = retention;
        this.names = names;
        this.reloads = reloads;
        this.plugin = plugin;
    }

    /**
     * Builds the command tree.
     *
     * @return the root node
     */
    public Node tree() {
        return Node.literal("me-ban")
                .then(Node.literal("ping")
                        .permission(PERMISSION_PING)
                        .executes(this::ping))
                .then(Node.literal("rules")
                        .permission(PERMISSION_RULES)
                        .executes(this::ruleSummary)
                        .then(Node.argument("id", Args.greedy())
                                .executes(this::ruleLookup)))
                .then(Node.literal("layouts")
                        .permission(PERMISSION_LAYOUTS)
                        .executes(this::layoutSummary)
                        .then(Node.argument("key", Args.word())
                                .executes(this::layoutInspect)))
                .then(Node.literal("annotations")
                        .permission(PERMISSION_ANNOTATIONS)
                        .executes(this::annotationSummary)
                        .then(Node.argument("name", Args.word())
                                .executes(this::annotationInspect)))
                .then(Node.literal("verbose")
                        .permission(PERMISSION_VERBOSE)
                        .executes(this::verboseShow)
                        .then(Node.argument("state", Args.word())
                                .executes(this::verboseSet)))
                .then(Node.literal("reload")
                        .permission("minutiae.command.reload")
                        .executes(this::reload))
                .then(Node.literal("prune")
                        .permission("minutiae.command.prune")
                        .executes(this::prunePreview)
                        .then(Node.literal("confirm").executes(this::pruneExecute)))
                .then(Node.literal("fingerprint")
                        .permission(PERMISSION_FINGERPRINT)
                        .then(Node.literal("adjudicate")
                                .permission(PERMISSION_ADJUDICATE)
                                .then(Node.argument("suspect", Args.word())
                                        .suggests(ctx -> onlineNames())
                                        .then(Node.literal("match")
                                                .executes(ctx -> adjudicate(ctx, true)))
                                        .then(Node.literal("distinct")
                                                .executes(ctx -> adjudicate(ctx, false)))))
                        .then(Node.literal("exempt")
                                .permission(PERMISSION_ADJUDICATE)
                                .then(Node.argument("first", Args.word())
                                        .suggests(ctx -> onlineNames())
                                        .then(Node.argument("second", Args.word())
                                                .suggests(ctx -> onlineNames())
                                                .executes(ctx -> exempt(ctx, true)))))
                        .then(Node.literal("unexempt")
                                .permission(PERMISSION_ADJUDICATE)
                                .then(Node.argument("first", Args.word())
                                        .suggests(ctx -> onlineNames())
                                        .then(Node.argument("second", Args.word())
                                                .suggests(ctx -> onlineNames())
                                                .executes(ctx -> exempt(ctx, false)))))
                        .then(Node.argument("name", Args.word())
                                .suggests(ctx -> onlineNames())
                                .executes(this::fingerprintInspect)));
    }

    private void ping(final Ctx ctx) {
        messages.send(ctx.sender(), MessageKey.DIAG_PING_PROBING);
        storage.ping().thenAccept(result -> {
            if (result.ok()) {
                final String latency = String.format(Locale.ROOT, "%.3f",
                        result.roundTripNs() / 1_000_000.0d);
                messages.send(ctx.sender(), MessageKey.DIAG_PING_OK,
                        Arg.s("latency", latency), Arg.n("schema", result.schemaVersion()));
            } else {
                messages.send(ctx.sender(), MessageKey.DIAG_PING_UNAVAILABLE);
            }
        });
    }

    private void ruleSummary(final Ctx ctx) {
        messages.send(ctx.sender(), MessageKey.DIAG_RULES_COUNT, Arg.n("count", rules.size()));
    }

    private void ruleLookup(final Ctx ctx) {
        final String id = ctx.str("id").trim();
        final String description = rules.describe(id);
        if (description == null) {
            messages.send(ctx.sender(), MessageKey.DIAG_RULES_UNDEFINED, Arg.s("id", id));
        } else {
            messages.send(ctx.sender(), MessageKey.DIAG_RULES_ENTRY,
                    Arg.s("id", id), Arg.s("description", description));
        }
    }

    private void layoutSummary(final Ctx ctx) {
        messages.send(ctx.sender(), MessageKey.DIAG_LAYOUTS_LIST,
                Arg.n("count", layouts.size()), Arg.s("keys", String.join(", ", layouts.keys())));
    }

    private void layoutInspect(final Ctx ctx) {
        final String key = ctx.str("key");
        final Layout layout = layouts.get(key);
        if (layout == null) {
            messages.send(ctx.sender(), MessageKey.DIAG_LAYOUTS_UNKNOWN, Arg.s("key", key));
            return;
        }

        final String ruleDesc = rules.describe(layout.rule());
        messages.send(ctx.sender(), MessageKey.DIAG_LAYOUT_HEADER, Arg.s("key", layout.key()));
        messages.send(ctx.sender(), MessageKey.DIAG_LAYOUT_MEASURE,
                Arg.measure(layout.measure().name()));
        messages.send(ctx.sender(), MessageKey.DIAG_LAYOUT_RULE,
                Arg.s("rule", layout.rule()), Arg.s("description", ruleDesc != null ? ruleDesc : "-"));
        messages.send(ctx.sender(), MessageKey.DIAG_LAYOUT_REASON,
                Arg.s("reason", layout.reason() != null ? layout.reason()
                        : messages.plain(ctx.sender(), MessageKey.DIAG_LAYOUT_REASON_INHERITED)));
        messages.send(ctx.sender(), MessageKey.DIAG_LAYOUT_DURATION,
                Arg.s("duration", layout.duration() != null ? layout.duration().format()
                        : messages.plain(ctx.sender(),
                        layout.measure().temporal() == Measure.Temporal.PERMANENT
                                ? MessageKey.DURATION_PERMANENT
                                : MessageKey.DURATION_NONE)));

        if (layout.escalation().length > 0) {
            final StringBuilder ladder = new StringBuilder();
            final DurationSpec[] esc = layout.escalation();
            for (int i = 0; i < esc.length; i++) {
                if (i > 0) {
                    ladder.append(" -> ");
                }
                ladder.append(esc[i].format());
            }
            messages.send(ctx.sender(), MessageKey.DIAG_LAYOUT_ESCALATION, Arg.s("ladder", ladder.toString()));
        }
        if (layout.annotations().length > 0) {
            messages.send(ctx.sender(), MessageKey.DIAG_LAYOUT_FLAGS,
                    Arg.s("flags", joinAnnotations(layout.annotations())));
        }
    }

    private void annotationSummary(final Ctx ctx) {
        final AnnotationSpec[] all = annotations.catalog().all();
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < all.length; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append('@').append(all[i].name());
        }
        messages.send(ctx.sender(), MessageKey.DIAG_ANNOTATIONS_LIST,
                Arg.n("count", all.length), Arg.s("names", sb.toString()));
    }

    private void annotationInspect(final Ctx ctx) {
        final String name = ctx.str("name");
        final AnnotationSpec spec = annotations.catalog().byName(name);
        if (spec == null) {
            messages.send(ctx.sender(), MessageKey.DIAG_ANNOTATION_UNKNOWN, Arg.s("name", name));
            return;
        }
        final var matrix = annotations.matrix();
        final long implied = matrix.closureOf(spec.ordinal()) & ~spec.bit();

        messages.send(ctx.sender(), MessageKey.DIAG_ANNOTATION_HEADER, Arg.s("name", spec.name()));
        messages.send(ctx.sender(), MessageKey.DIAG_ANNOTATION_SCOPE, Arg.s("scope", spec.scope().name()));
        messages.send(ctx.sender(), MessageKey.DIAG_ANNOTATION_PERMISSION,
                Arg.s("permission", spec.permission()));
        messages.send(ctx.sender(), MessageKey.DIAG_ANNOTATION_IMPLIES, Arg.s("names", joinNames(implied)));
        messages.send(ctx.sender(), MessageKey.DIAG_ANNOTATION_REQUIRES,
                Arg.s("names", joinNames(matrix.requiresOf(spec.ordinal()))));
        messages.send(ctx.sender(), MessageKey.DIAG_ANNOTATION_CONFLICTS,
                Arg.s("names", joinNames(matrix.conflictsOf(spec.ordinal()))));
    }

    private void verboseShow(final Ctx ctx) {
        final boolean v = preferences.isVerbose(ctx.sender());
        messages.send(ctx.sender(), v ? MessageKey.PREF_VERBOSE_ON : MessageKey.PREF_VERBOSE_OFF);
    }

    private void verboseSet(final Ctx ctx) {
        if (!(ctx.sender() instanceof Player player)) {
            messages.send(ctx.sender(), MessageKey.PREF_CONSOLE);
            return;
        }
        final String s = ctx.str("state").toLowerCase(java.util.Locale.ROOT);
        final boolean value = s.equals("on") || s.equals("true") || s.equals("yes");
        preferences.setVerbose(player, value);
        messages.send(player, value ? MessageKey.PREF_VERBOSE_ON : MessageKey.PREF_VERBOSE_OFF);
    }

    private void fingerprintInspect(final Ctx ctx) {
        final String name = ctx.str("name");
        final Player player = Bukkit.getPlayerExact(name);
        if (player == null) {
            messages.send(ctx.sender(), MessageKey.FINGERPRINT_NOT_ONLINE, Arg.s("name", name));
            return;
        }

        final Session session = fingerprint.sessions().get(player.getUniqueId());
        messages.send(ctx.sender(), MessageKey.FINGERPRINT_HEADER, Arg.s("name", name));
        if (session == null) {
            messages.send(ctx.sender(), MessageKey.FINGERPRINT_NO_SESSION);
        } else {
            signalLine(ctx, SignalType.IP_FULL.configKey(), SignalCollector.fullIp(session.address()));
            signalLine(ctx, SignalType.IP_SUBNET.configKey(), SignalCollector.subnet(session.address()));
            signalLine(ctx, SignalType.LOCALE.configKey(), session.locale());
            signalLine(ctx, SignalType.CLIENT_BRAND.configKey(), session.brand());
            signalLine(ctx, SignalType.NAME_PATTERN.configKey(),
                    SignalCollector.namePattern(session.name()));
        }

        fingerprint.scorePlayer(player).thenAccept(match -> {
            if (match == null) {
                messages.send(ctx.sender(), MessageKey.FINGERPRINT_NO_MATCH);
            } else {
                final String score = String.format(Locale.ROOT, "%.2f", match.score());
                messages.send(ctx.sender(), MessageKey.FINGERPRINT_MATCH,
                        Arg.s("banned", match.bannedUuid()), Arg.s("score", score),
                        Arg.n("signals", match.matchedSignals()));
            }
        });
    }

    /**
     * Records a moderator's verdict on the most recent evasion alert of an
     * account. A confirmed match reinforces the reliability of every signal type
     * that carried the flag; a distinct verdict penalises them and additionally
     * records the pair as distinct persons so the same household is not flagged
     * again.
     */
    private void adjudicate(final Ctx ctx, final boolean match) {
        final String name = ctx.str("suspect");
        final CommandSender to = ctx.sender();
        names.resolveAccount(name).thenAccept(uuid -> {
            if (uuid == null) {
                messages.send(to, MessageKey.FINGERPRINT_UNKNOWN_ACCOUNT, Arg.s("name", name));
                return;
            }
            final FingerprintService.Alert alert = fingerprint.lastAlert(uuid);
            if (alert == null) {
                messages.send(to, MessageKey.FINGERPRINT_NO_ALERT, Arg.s("name", name));
                return;
            }
            final long now = System.currentTimeMillis();
            CompletableFuture<Void> step =
                    fingerprint.engine().adjudicate(alert.agreedTypes(), match);
            if (!match) {
                step = step.thenCompose(ignored -> fingerprint.engine()
                        .exempt(uuid.toString(), alert.bannedUuid(), to.getName(), now));
            }
            step.whenComplete((ignored, err) -> {
                if (err != null) {
                    messages.send(to, MessageKey.ERROR_COMMAND, Arg.s("error", rootMessage(err)));
                    return;
                }
                fingerprint.clearAlert(uuid);
                messages.send(to, MessageKey.FINGERPRINT_ADJUDICATED,
                        Arg.s("name", name),
                        Arg.key("verdict", match
                                ? MessageKey.FINGERPRINT_VERDICT_MATCH
                                : MessageKey.FINGERPRINT_VERDICT_DISTINCT));
            });
        });
    }

    /** Records or removes a distinct-person assertion between two accounts. */
    private void exempt(final Ctx ctx, final boolean add) {
        final String first = ctx.str("first");
        final String second = ctx.str("second");
        final CommandSender to = ctx.sender();
        names.resolveAccount(first)
                .thenCombine(names.resolveAccount(second), (a, b) -> new UUID[]{a, b})
                .thenAccept(pair -> {
                    if (pair[0] == null) {
                        messages.send(to, MessageKey.FINGERPRINT_UNKNOWN_ACCOUNT,
                                Arg.s("name", first));
                        return;
                    }
                    if (pair[1] == null) {
                        messages.send(to, MessageKey.FINGERPRINT_UNKNOWN_ACCOUNT,
                                Arg.s("name", second));
                        return;
                    }
                    if (pair[0].equals(pair[1])) {
                        messages.send(to, MessageKey.FINGERPRINT_EXEMPT_SELF);
                        return;
                    }
                    final String a = pair[0].toString();
                    final String b = pair[1].toString();
                    if (add) {
                        fingerprint.engine().exempt(a, b, to.getName(), System.currentTimeMillis())
                                .whenComplete((ignored, err) -> {
                                    if (err != null) {
                                        messages.send(to, MessageKey.ERROR_COMMAND,
                                                Arg.s("error", rootMessage(err)));
                                        return;
                                    }
                                    messages.send(to, MessageKey.FINGERPRINT_EXEMPTED,
                                            Arg.s("first", first), Arg.s("second", second));
                                });
                    } else {
                        fingerprint.engine().unexempt(a, b).whenComplete((removed, err) -> {
                            if (err != null) {
                                messages.send(to, MessageKey.ERROR_COMMAND,
                                        Arg.s("error", rootMessage(err)));
                                return;
                            }
                            messages.send(to, removed
                                            ? MessageKey.FINGERPRINT_UNEXEMPTED
                                            : MessageKey.FINGERPRINT_NOT_EXEMPT,
                                    Arg.s("first", first), Arg.s("second", second));
                        });
                    }
                });
    }

    private static List<String> onlineNames() {
        final List<String> out = new ArrayList<>();
        for (final Player p : Bukkit.getOnlinePlayers()) {
            out.add(p.getName());
        }
        return out;
    }

    private static String rootMessage(final Throwable t) {
        Throwable c = t;
        while (c.getCause() != null) {
            c = c.getCause();
        }
        final String m = c.getMessage();
        return m != null ? m : c.getClass().getSimpleName();
    }

    private void signalLine(final Ctx ctx, final String label, final String value) {
        messages.send(ctx.sender(), MessageKey.FINGERPRINT_LINE,
                Arg.s("label", label), Arg.s("value", value != null ? value : "-"));
    }

    private String joinAnnotations(final RawAnnotation[] arr) {
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(arr[i].toDisplay());
        }
        return sb.toString();
    }

    private String joinNames(final long mask) {
        if (mask == 0L) {
            return "-";
        }
        final List<String> names = annotations.namesOf(mask);
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append('@').append(names.get(i));
        }
        return sb.toString();
    }

    /**
     * Reports the configured retention horizons without removing any row. No
     * count is shown: counting each table would cost a full scan per table for
     * information the operator can obtain from the executed prune itself.
     */
    private void prunePreview(final Ctx ctx) {
        if (!retention.enabled()) {
            messages.send(ctx.sender(), MessageKey.PRUNE_DISABLED);
            return;
        }
        messages.send(ctx.sender(), MessageKey.PRUNE_PREVIEW,
                Arg.n("signals", retention.signalDays()),
                Arg.n("transcripts", retention.transcriptDays()),
                Arg.n("sessions", retention.sessionDays()),
                Arg.n("audit", retention.auditDays()),
                Arg.n("firings", retention.firingDays()),
                Arg.n("addresses", retention.addressDays()));
    }

    private void pruneExecute(final Ctx ctx) {
        if (!retention.enabled()) {
            messages.send(ctx.sender(), MessageKey.PRUNE_DISABLED);
            return;
        }
        final CommandSender to = ctx.sender();
        storage.pruneRetention(retention, System.currentTimeMillis())
                .whenComplete((result, err) -> {
                    if (err != null) {
                        messages.send(to, MessageKey.ERROR_ENFORCE_FAILED,
                                Arg.s("error", err.getMessage()));
                        return;
                    }
                    messages.send(to, MessageKey.PRUNE_DONE,
                            Arg.n("total", result.total()),
                            Arg.n("signals", result.signals()),
                            Arg.n("transcripts", result.transcripts()),
                            Arg.n("sessions", result.sessions()),
                            Arg.n("audit", result.audit()),
                            Arg.n("firings", result.firings()),
                            Arg.n("addresses", result.addresses()));
                });
    }

    private void reload(final Ctx ctx) {
        plugin.reloadConfig();
        final ReloadManager.Result result = reloads.reloadAll();
        messages.send(ctx.sender(), MessageKey.RELOAD_DONE,
                Arg.n("ok", result.succeeded()), Arg.n("failed", result.failed()));
    }
}