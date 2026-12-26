package org.synergyst.minutiae.execute;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.synergyst.minutiae.annotation.AnnotationRegistry;
import org.synergyst.minutiae.annotation.RawAnnotation;
import org.synergyst.minutiae.command.RecentIds;
import org.synergyst.minutiae.message.Arg;
import org.synergyst.minutiae.message.MessageKey;
import org.synergyst.minutiae.message.MessageService;
import org.synergyst.minutiae.message.ReasonData;
import org.synergyst.minutiae.notify.NotificationService;
import org.synergyst.minutiae.preference.PreferenceService;
import org.synergyst.minutiae.rank.RankConfig;
import org.synergyst.minutiae.resolve.ResolvedSanction;
import org.synergyst.minutiae.storage.AmendResult;
import org.synergyst.minutiae.time.DurationSpec;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Reports the outcome of an issuance: the reply to the issuer, the dry-run preview, the public announcement, and the staff notifications.
 *
 * <p>Every measure shown to a player or staff member is rendered through the rich {@code measure} argument, so broadcasts and notifications display each recipient's localised measure name. The issuer's report is compact or verbose by the issuer's preference. A stayed, suspended, warn-downgraded, silent, or shadowed sanction is not announced.
 *
 * <p>Rank resolution inspects live permissions and reporting touches online players; every method must run on the server main thread.
 */
public final class IssuanceReporter {

    private static final DateTimeFormatter WHEN =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private final MessageService messages;
    private final AnnotationRegistry annotations;
    private final PreferenceService preferences;
    private final Supplier<BroadcastConfig> broadcast;
    private final NotificationService notifications;
    private final RankConfig ranks;
    private final RecentIds recentIds;
    private final JavaPlugin plugin;

    /**
     * Creates the reporter.
     *
     * @param messages      localisation service
     * @param annotations   annotation model, for rendering implied annotations
     * @param preferences   per-staff report preferences
     * @param broadcast     public announcement configuration
     * @param notifications staff notification service
     * @param ranks         rank catalogue for issuer attribution
     * @param recentIds     recent-identifier ring feeding tab completion
     * @param plugin        owning plugin, for the online-player set
     */
    public IssuanceReporter(final MessageService messages,
                            final AnnotationRegistry annotations,
                            final PreferenceService preferences,
                            final Supplier<BroadcastConfig> broadcast,
                            final NotificationService notifications,
                            final RankConfig ranks,
                            final RecentIds recentIds,
                            final JavaPlugin plugin) {
        this.messages = messages;
        this.annotations = annotations;
        this.preferences = preferences;
        this.broadcast = broadcast;
        this.notifications = notifications;
        this.ranks = ranks;
        this.recentIds = recentIds;
        this.plugin = plugin;
    }

    /**
     * Resolves the rank identifier an issuer is attributed under.
     *
     * @param issuer the issuing sender
     * @return the rank identifier
     */
    public String rankOf(final CommandSender issuer) {
        return ranks.resolve(issuer);
    }

    /**
     * Sends one keyed message to a sender.
     *
     * @param to   the recipient
     * @param key  the message key
     * @param args the message arguments
     */
    public void reply(final CommandSender to, final MessageKey key, final Arg... args) {
        messages.send(to, key, args);
    }

    /**
     * Renders the dry-run preview of a sanction that was resolved and not applied.
     *
     * @param to       the issuer
     * @param r        the resolved sanction
     * @param target   the resolved target
     * @param outcome  the computed outcome, carrying no identifier
     * @param issuedAt the issue timestamp the sanction would carry
     * @param staff    the attributed staff name
     */
    public void preview(final CommandSender to, final ResolvedSanction r, final TargetRef target,
                        final ExecutionOutcome outcome, final long issuedAt, final String staff) {
        messages.send(to, MessageKey.SANCTION_DRY_RUN);
        verboseLines(to, r, target, outcome, issuedAt, staff);
        messages.send(to, MessageKey.SANCTION_DRY_RUN_FOOTER);
    }

    /**
     * Reports a persisted sanction: records its identifier for completion, replies to the issuer, announces it publicly when eligible, and dispatches the requested notifications.
     *
     * @param issuer   the issuer
     * @param r        the resolved sanction
     * @param target   the resolved target
     * @param outcome  the persisted outcome
     * @param issuedAt the issue timestamp
     * @param staff    the attributed staff name
     * @param rankId   the issuer's rank identifier
     */
    public void issued(final CommandSender issuer, final ResolvedSanction r, final TargetRef target,
                       final ExecutionOutcome outcome, final long issuedAt, final String staff,
                       final String rankId) {
        // The identifier enters the ring before the report prints it, so it completes as soon as the moderator can read it.
        recentIds.recordSanction(outcome.banId(), target.uuid());
        report(issuer, r, target, outcome, issuedAt, staff);
        // A sanction that awaits its second signature has imposed nothing yet, so it is neither announced nor summarised as applied. Staff are told that a signature is due instead, on the default channels: the request concerns whoever can sign.
        if (outcome.unsigned()) {
            messages.send(issuer, MessageKey.COSIGN_HINT, Arg.n("id", outcome.banId()));
            notifications.dispatch(List.of(), MessageKey.NOTIFY_COSIGN_DUE,
                    Arg.n("id", outcome.banId()),
                    Arg.measure(outcome.effectiveMeasure().name()),
                    Arg.s("target", target.name()),
                    Arg.s("staff", staff));
            return;
        }
        announce(r, target, outcome, staff, rankId, issuedAt);
        dispatchNotifications(r, target, outcome, staff, rankId);
    }

    /**
     * Reports an amendment to the sender that made it, naming each changed field in the sender's locale.
     *
     * @param to     the amending sender
     * @param id     the amended sanction identifier
     * @param result the amendment outcome
     */
    public void amended(final CommandSender to, final long id, final AmendResult result) {
        final AmendResult.Changes ch = result.changes();
        final List<String> parts = new ArrayList<>(5);
        if (ch.ruleTo() != null) {
            parts.add(messages.plain(to, MessageKey.REVISION_RULE,
                    Arg.s("from", ch.ruleFrom() != null ? ch.ruleFrom() : "-"), Arg.s("to", ch.ruleTo())));
        }
        if (ch.reason()) {
            parts.add(messages.plain(to, MessageKey.REVISION_REASON));
        }
        if (ch.expiry()) {
            parts.add(messages.plain(to, MessageKey.REVISION_EXPIRY,
                    Arg.s("from", moment(to, ch.expiresFrom())), Arg.s("to", moment(to, ch.expiresTo()))));
        }
        if (ch.creditedMs() > 0L) {
            parts.add(messages.plain(to, MessageKey.REVISION_CREDITED, Arg.s("duration",
                    messages.durationText(messages.localeTagFor(to), new DurationSpec(ch.creditedMs(), false)))));
        }
        if (ch.provisions() > 0) {
            parts.add(messages.plain(to, MessageKey.REVISION_PROVISIONS, Arg.n("count", ch.provisions())));
        }
        if (ch.confirmed()) {
            parts.add(messages.plain(to, MessageKey.REVISION_CONFIRMED));
        }
        final String diff = parts.isEmpty()
                ? messages.plain(to, MessageKey.REVISION_NONE)
                : String.join(messages.plain(to, MessageKey.REVISION_SEPARATOR), parts);
        messages.send(to, MessageKey.SANCTION_AMENDED, Arg.n("id", id), Arg.s("diff", diff));
    }

    /** Renders an expiry timestamp for display; zero denotes a sanction that never expires. */
    private String moment(final CommandSender to, final long epochMs) {
        return epochMs == 0L
                ? messages.plain(to, MessageKey.REVISION_NO_EXPIRY)
                : WHEN.format(Instant.ofEpochMilli(epochMs));
    }

    private void report(final CommandSender to, final ResolvedSanction r, final TargetRef target,
                        final ExecutionOutcome o, final long issuedAt, final String staff) {
        if (!preferences.isVerbose(to)) {
            messages.send(to, MessageKey.SANCTION_COMPACT,
                    Arg.s("target", target.name()),
                    Arg.measure(o.effectiveMeasure().name()),
                    Arg.duration(o.finalDuration()),
                    Arg.reason(reasonData(to, r, o, staff, issuedAt)));
            return;
        }
        if (o.warned()) {
            messages.send(to, MessageKey.SANCTION_WARNING);
        } else if (o.unsigned()) {
            messages.send(to, MessageKey.SANCTION_UNSIGNED);
        } else if (o.suspended()) {
            messages.send(to, MessageKey.SANCTION_SUSPENDED);
        } else {
            messages.send(to, o.stayed() ? MessageKey.SANCTION_STAYED : MessageKey.SANCTION_APPLIED);
        }
        verboseLines(to, r, target, o, issuedAt, staff);
        if (o.staysActivated() > 0) {
            messages.send(to, MessageKey.LINE_STAYS_ACTIVATED, Arg.n("count", o.staysActivated()));
        }
        if (o.suspendedActivated() > 0) {
            messages.send(to, MessageKey.LINE_SUSPENDED_ACTIVATED, Arg.n("count", o.suspendedActivated()));
        }
        messages.send(to, MessageKey.LINE_ID, Arg.n("id", o.banId()));
    }

    private void verboseLines(final CommandSender to, final ResolvedSanction r, final TargetRef target,
                              final ExecutionOutcome o, final long issuedAt, final String staff) {
        messages.send(to, MessageKey.LINE_TARGET, Arg.s("target", target.name()));
        messages.send(to, MessageKey.LINE_MEASURE, Arg.measure(o.effectiveMeasure().name()));
        messages.send(to, MessageKey.LINE_LAYOUT,
                Arg.s("layout", r.layoutKey() != null ? "::" + r.layoutKey()
                        : messages.plain(to, MessageKey.SANCTION_LAYOUT_MANUAL)));
        messages.send(to, MessageKey.LINE_RULE, Arg.s("rule", ruleWithCounts(r)));
        messages.send(to, MessageKey.LINE_REASON, Arg.reason(reasonData(to, r, o, staff, issuedAt)));
        if (o.warned()) {
            messages.send(to, MessageKey.LINE_WARNING,
                    Arg.n("count", o.warningNumber()), Arg.n("required", o.warnRequired()));
        } else if (o.escalated()) {
            messages.send(to, MessageKey.LINE_DURATION_ESCALATED,
                    Arg.duration(o.finalDuration()), Arg.n("prior", o.priorSanctions()));
        } else {
            messages.send(to, MessageKey.LINE_DURATION, Arg.duration(o.finalDuration()));
        }
        if (r.windows().stay() != null) {
            messages.send(to, MessageKey.LINE_STAY, Arg.duration(r.windows().stay()));
        }
        // A term appended to another is reported with the moment it begins to run; the sanction itself is in force at once.
        if (o.startsAt() != 0L) {
            messages.send(to, MessageKey.LINE_TERM_START,
                    Arg.s("when", WHEN.format(Instant.ofEpochMilli(o.startsAt()))));
        }
        if (o.unsigned()) {
            messages.send(to, MessageKey.LINE_COSIGN);
        }
        messages.send(to, MessageKey.LINE_FLAGS, Arg.s("flags", flagsLine(to, r)));
    }

    private void announce(final ResolvedSanction r, final TargetRef target, final ExecutionOutcome o,
                          final String staff, final String rankId, final long issuedAt) {
        if (o.stayed() || o.warned() || o.suspended()) {
            return;
        }
        final boolean silent = r.explicit().containsKey("silent") || r.explicit().containsKey("shadow");
        if (silent || !broadcast.get().broadcasts(o.effectiveMeasure())) {
            return;
        }
        for (final Player player : plugin.getServer().getOnlinePlayers()) {
            messages.send(player, MessageKey.BROADCAST_SANCTION,
                    Arg.s("target", target.name()),
                    Arg.s("staff", staff),
                    Arg.rank(rankId, "by"),
                    Arg.measure(o.effectiveMeasure().name()),
                    Arg.duration(o.finalDuration()),
                    Arg.reason(reasonData(player, r, o, staff, issuedAt)));
        }
    }

    private void dispatchNotifications(final ResolvedSanction r, final TargetRef target,
                                       final ExecutionOutcome outcome, final String staff,
                                       final String rankId) {
        // An empty selection means no notification was requested; passed on, it would select the default channels.
        if (r.attribution().channels().isEmpty()) {
            return;
        }
        notifications.dispatch(r.attribution().channels(), MessageKey.NOTIFY_SUMMARY,
                Arg.s("staff", staff),
                Arg.rank(rankId, "by"),
                Arg.measure(outcome.effectiveMeasure().name()),
                Arg.s("target", target.name()),
                Arg.s("rule", r.rule() != null ? r.rule() : "-"),
                Arg.duration(outcome.finalDuration()),
                Arg.s("reason", r.reason() != null ? r.reason() : "-"));
    }

    /** Builds the reason hover-card data for one recipient. The duration field is localised to the recipient's locale at construction, since the card data carries plain strings. */
    private ReasonData reasonData(final CommandSender to, final ResolvedSanction r, final ExecutionOutcome o,
                                  final String staff, final long issuedAt) {
        return new ReasonData(
                r.reason(),
                o.effectiveMeasure().name(),
                r.rule() != null ? r.rule() : "-",
                messages.durationText(messages.localeTagFor(to), o.finalDuration()),
                staff,
                WHEN.format(Instant.ofEpochMilli(issuedAt)));
    }

    private static String ruleWithCounts(final ResolvedSanction r) {
        final StringBuilder sb = new StringBuilder();
        sb.append(r.rule() != null ? r.rule() : "-");
        for (final String c : r.counts()) {
            sb.append(" +").append(c);
        }
        return sb.toString();
    }

    /** Renders the flags line: explicit annotations in their canonical token form followed by implied annotations, the latter marked through the localised implied-flag fragment in the recipient's locale. */
    private String flagsLine(final CommandSender to, final ResolvedSanction r) {
        final StringBuilder sb = new StringBuilder(64);
        for (final RawAnnotation a : r.explicit().values()) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(a.toDisplay());
        }
        for (final String name : annotations.namesOf(r.mask())) {
            if (!r.explicit().containsKey(name)) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(messages.plain(to, MessageKey.SANCTION_FLAG_IMPLIED, Arg.s("name", name)));
            }
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }
}