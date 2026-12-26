package org.synergyst.minutiae.web.hive;

import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.synergyst.minutiae.behaviour.Behaviour;
import org.synergyst.minutiae.chat.TranscriptCsv;
import org.synergyst.minutiae.dispatch.ArmedRule;
import org.synergyst.minutiae.dispatch.DispatchEngine;
import org.synergyst.minutiae.engine.EventKind;
import org.synergyst.minutiae.execute.LiftKind;
import org.synergyst.minutiae.fingerprint.EvidenceContribution;
import org.synergyst.minutiae.fingerprint.FingerprintService;
import org.synergyst.minutiae.fingerprint.MatchEvidence;
import org.synergyst.minutiae.fingerprint.MatchingSignalRow;
import org.synergyst.minutiae.fingerprint.ProbeArrays;
import org.synergyst.minutiae.fingerprint.SignalCollector;
import org.synergyst.minutiae.fingerprint.SignalType;
import org.synergyst.minutiae.lang.plan.TriggerPlan;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.message.Arg;
import org.synergyst.minutiae.message.MessageKey;
import org.synergyst.minutiae.message.MessageService;
import org.synergyst.minutiae.name.NameService;
import org.synergyst.minutiae.rule.RuleRegistry;
import org.synergyst.minutiae.storage.*;
import org.synergyst.minutiae.time.DurationSpec;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.synergyst.minutiae.message.MessageKey.*;

/**
 * The projection logic behind every hive.
 *
 * <p>The cases hive expresses sanction provenance as hierarchy: a subject descends into its sanctions, grouped by measure, then by the enforcer who imposed each, then into the individual sanction, whose own subtree carries its cited provisions, captured signals, amendments, woven children, and audit trail. Where a subject was sanctioned with the same measure by several enforcers, each enforcer is a distinct branch; where an enforcer imposed the measure more than once, each imposition is a distinct branch. Nothing is cross-linked laterally: to follow who sanctioned whom, one descends the tree.
 *
 * <p>The appeals, amends, and system hives collect their respective concerns in the same descending fashion. All rows are drawn read-only from the authoritative storage layer and the live automaton engine; no method mutates state.
 *
 * <h2>Text</h2>
 * <p>Path segments and value names are technical identifiers and are never translated: a client addresses nodes and recognises values by them. Everything shown beside them (node labels, value captions, statuses, composed fragments) is rendered through the message service in the default locale, since a panel session carries no player locale. Data that originates in storage (names, reasons, rule identifiers, action codes) is shown as stored.
 */
public final class HiveProviders {

    private static final DateTimeFormatter WHEN =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());
    private static final int PAGE = 250;
    private static final int PER_SUBJECT = 500;
    private static final long CLUSTER_TTL_MS = 30_000L;
    private static final int CLUSTER_LINK_CAP = 50_000;

    private final Storage storage;
    private final RuleRegistry rules;
    private final FingerprintService fingerprint;
    private final NameService names;
    private final DispatchEngine dispatch;
    private final MessageService messages;
    private final JavaPlugin plugin;
    private final long startMillis;

    private final AtomicReference<CompletableFuture<ClusterIndex>> clusterBuild = new AtomicReference<>();
    private volatile ClusterIndex clusterCache;

    /**
     * Creates the projection.
     *
     * @param storage     persistence backend
     * @param rules       rule registry, for provision texts
     * @param fingerprint fingerprint service, for live scoring and clustering inputs
     * @param names       account-name resolver
     * @param dispatch    automaton engine, for live arming and breaker state
     * @param messages    localisation service rendering every label
     * @param plugin      owning plugin, for the online-player set
     * @param startMillis process start time, for the uptime value
     */
    public HiveProviders(final Storage storage,
                         final RuleRegistry rules,
                         final FingerprintService fingerprint,
                         final NameService names,
                         final DispatchEngine dispatch,
                         final MessageService messages,
                         final JavaPlugin plugin,
                         final long startMillis) {
        this.storage = storage;
        this.rules = rules;
        this.fingerprint = fingerprint;
        this.names = names;
        this.dispatch = dispatch;
        this.messages = messages;
        this.plugin = plugin;
        this.startMillis = startMillis;
    }

    // ----------------------------------------------------------------------
    // Root
    // ----------------------------------------------------------------------

    /** Resolves the root: the enumeration of hives. */
    public CompletableFuture<HiveKey> root(final HivePath path) {
        return done(new HiveKey(HivePath.ROOT, "/", List.of(
                plain(HiveNames.CASES),
                plain(HiveNames.APPEALS),
                plain(HiveNames.AMENDS),
                plain(HiveNames.FINGERPRINTS),
                plain(HiveNames.SYSTEM)),
                List.of()));
    }

    // ----------------------------------------------------------------------
    // HKEY_CASES : Players / <subject> / Sanctions / <MEASURE> / <staff> / #<id>
    // ----------------------------------------------------------------------

    /** Resolves the cases hive. */
    public CompletableFuture<HiveKey> cases(final HivePath path) {
        if (path.depth() == 1) {
            return done(new HiveKey(path, HiveNames.CASES, List.of(folder("Players", HIVE_NODE_PLAYERS)), List.of()));
        }
        if (!path.seg(1).equals("Players")) {
            return done(null);
        }
        if (path.depth() == 2) {
            return storage.distinctSubjects(PAGE, 0).thenApply(uuids -> {
                final List<HiveChild> kids = new ArrayList<>(uuids.size());
                for (final String uuid : uuids) {
                    kids.add(new HiveChild(uuid, offlineName(uuid), true));
                }
                return node(path, HIVE_NODE_PLAYERS, kids, List.of(i("Subjects", HIVE_VALUE_SUBJECTS, uuids.size())));
            });
        }
        final String uuid = path.seg(2);
        if (path.depth() == 3) {
            return done(new HiveKey(path, offlineName(uuid), List.of(
                    folder("Sanctions", HIVE_NODE_SANCTIONS), folder("Lifts", HIVE_NODE_LIFTS),
                    folder("Joinders", HIVE_NODE_JOINDERS)),
                    List.of(v("Name", HIVE_VALUE_NAME, offlineName(uuid)), v("UUID", HIVE_VALUE_UUID, uuid))));
        }
        return switch (path.seg(3)) {
            case "Sanctions" -> sanctionsBranch(path, uuid);
            case "Lifts" -> liftsBranch(path, uuid);
            case "Joinders" -> joindersBranch(path, uuid);
            default -> done(null);
        };
    }

    private CompletableFuture<HiveKey> sanctionsBranch(final HivePath path, final String uuid) {
        // A sanction node is resolved by its identifier. The row must be visible and must agree with every segment above it, so a hidden record, or one of another subject, measure, or enforcer, is not reachable by addressing it directly.
        if (path.depth() >= 7) {
            final long id = num(path.seg(6));
            return storage.findVisibleSanction(id).thenCompose(found ->
                    found == null || !found.uuid().equals(uuid) || !found.measure().equals(path.seg(4))
                            || !found.staff().equals(path.seg(5))
                            ? done(null) : sanctionSubtree(path, id, 7));
        }
        return storage.listSanctions(uuid, PER_SUBJECT, 0, false).thenApply(all -> {
            // Depth 4: the measures under which this subject holds any sanction.
            if (path.depth() == 4) {
                final List<HiveChild> kids = new ArrayList<>();
                for (final Measure m : Measure.values()) {
                    if (all.stream().anyMatch(v -> m.name().equals(v.measure()))) {
                        kids.add(new HiveChild(m.name(), measureText(m.name()), true));
                    }
                }
                return node(path, HIVE_NODE_SANCTIONS, kids, List.of(i("Total", HIVE_VALUE_TOTAL, all.size())));
            }
            final String measure = path.seg(4);
            final List<SanctionView> byMeasure = all.stream().filter(v -> measure.equals(v.measure())).toList();

            // Depth 5: the enforcers who imposed this measure on this subject.
            if (path.depth() == 5) {
                final Set<String> staff = new LinkedHashSet<>();
                for (final SanctionView v : byMeasure) {
                    staff.add(v.staff());
                }
                final List<HiveChild> kids = new ArrayList<>(staff.size());
                for (final String s : staff) {
                    kids.add(plain(s));
                }
                return new HiveKey(path, measureText(measure), kids,
                        List.of(i("Count", HIVE_VALUE_COUNT, byMeasure.size())));
            }
            final String staff = path.seg(5);
            final List<SanctionView> byStaff = byMeasure.stream().filter(v -> staff.equals(v.staff())).toList();

            // Depth 6: each individual sanction this enforcer imposed. Deeper paths are resolved by direct lookup before this listing is fetched.
            final List<HiveChild> kids = new ArrayList<>(byStaff.size());
            for (final SanctionView v : byStaff) {
                kids.add(new HiveChild(String.valueOf(v.id()), "#" + v.id() + "  " + statusText(v), true));
            }
            return new HiveKey(path, staff, kids, List.of(i("Count", HIVE_VALUE_COUNT, byStaff.size())));
        });
    }

    private CompletableFuture<HiveKey> liftsBranch(final HivePath path, final String uuid) {
        if (path.depth() >= 5) {
            final long id = num(path.seg(4));
            return storage.findVisibleSanction(id).thenApply(found ->
                    found == null || !found.uuid().equals(uuid) || found.liftedAt() == 0L
                            ? null : new HiveKey(path, "#" + id, List.of(), sanctionValues(found)));
        }
        return storage.listSanctions(uuid, PER_SUBJECT, 0, false).thenApply(all -> {
            final List<SanctionView> lifted = all.stream().filter(v -> v.liftedAt() != 0L).toList();
            final List<HiveChild> kids = new ArrayList<>(lifted.size());
            for (final SanctionView v : lifted) {
                kids.add(new HiveChild(String.valueOf(v.id()),
                        "#" + v.id() + "  " + measureText(v.measure()) + "  " + by(safe(v.liftedBy())), false));
            }
            return node(path, HIVE_NODE_LIFTS, kids, List.of(i("Count", HIVE_VALUE_COUNT, lifted.size())));
        });
    }

    private CompletableFuture<HiveKey> joindersBranch(final HivePath path, final String uuid) {
        if (path.depth() >= 5) {
            final long id = num(path.seg(4));
            return storage.findVisibleSanction(id).thenApply(found ->
                    found == null || !found.uuid().equals(uuid) || found.parentId() == 0L
                            ? null : new HiveKey(path, "#" + id, List.of(), sanctionValues(found)));
        }
        return storage.listSanctions(uuid, PER_SUBJECT, 0, false).thenApply(all -> {
            final List<SanctionView> woven = all.stream().filter(v -> v.parentId() != 0L).toList();
            final List<HiveChild> kids = new ArrayList<>(woven.size());
            for (final SanctionView v : woven) {
                kids.add(new HiveChild(String.valueOf(v.id()),
                        "#" + v.id() + "  " + text(HIVE_TEXT_UNDER, Arg.n("parent", v.parentId())), false));
            }
            return node(path, HIVE_NODE_JOINDERS, kids, List.of(i("Count", HIVE_VALUE_COUNT, woven.size())));
        });
    }

    /**
     * Resolves a sanction and its subtree. {@code base} is the path depth at which the sanction identifier's node begins.
     */
    private CompletableFuture<HiveKey> sanctionSubtree(final HivePath path, final long id, final int base) {
        return storage.findSanction(id).thenCompose(v -> {
            if (v == null) {
                return done(null);
            }
            if (path.depth() == base) {
                return done(new HiveKey(path, "#" + id, List.of(
                        folder("Provisions", HIVE_NODE_PROVISIONS), folder("Signals", HIVE_NODE_SIGNALS),
                        folder("Transcript", HIVE_NODE_TRANSCRIPT), folder("Rationale", HIVE_NODE_RATIONALE),
                        folder("Amends", HIVE_NODE_AMENDS), folder("Weaves", HIVE_NODE_WEAVES),
                        folder("Trail", HIVE_NODE_TRAIL), folder("Evidence", HIVE_NODE_EVIDENCE),
                        folder("Revisions", HIVE_NODE_REVISIONS)),
                        sanctionValues(v)));
            }
            return switch (path.seg(base)) {
                case "Provisions" -> provisions(path, id, base + 1);
                case "Signals" -> signals(path, id, base + 1);
                case "Amends" -> amendsOf(path, id, base + 1);
                case "Weaves" -> weavesOf(path, id, base + 1);
                case "Trail" -> trailOf(path, id, base + 1);
                case "Evidence" -> evidenceOf(path, id, base + 1);
                case "Revisions" -> revisionsOf(path, id, base + 1);
                case "Transcript" -> transcript(path, id);
                case "Rationale" -> rationale(path, id);
                default -> done(null);
            };
        });
    }

    private CompletableFuture<HiveKey> provisions(final HivePath path, final long id, final int itemDepth) {
        return storage.listProvisions(id).thenApply(list -> {
            if (path.depth() == itemDepth) {
                final List<HiveChild> kids = new ArrayList<>(list.size());
                for (final String r : list) {
                    kids.add(new HiveChild(r, null, false));
                }
                return node(path, HIVE_NODE_PROVISIONS, kids, List.of(i("Count", HIVE_VALUE_COUNT, list.size())));
            }
            final String r = path.seg(itemDepth);
            return list.contains(r)
                    ? new HiveKey(path, r, List.of(), List.of(
                    v("Rule", HIVE_VALUE_RULE, r), v("Text", HIVE_VALUE_TEXT, safe(rules.describe(r)))))
                    : null;
        });
    }

    private CompletableFuture<HiveKey> signals(final HivePath path, final long id, final int itemDepth) {
        return storage.listSignals(id).thenApply(list -> {
            if (path.depth() == itemDepth) {
                final List<HiveChild> kids = new ArrayList<>(list.size());
                for (int n = 0; n < list.size(); n++) {
                    kids.add(new HiveChild(String.valueOf(n), SignalType.fromCode(list.get(n).type()).configKey(), false));
                }
                return node(path, HIVE_NODE_SIGNALS, kids, List.of(i("Count", HIVE_VALUE_COUNT, list.size())));
            }
            final int n = (int) num(path.seg(itemDepth));
            if (n < 0 || n >= list.size()) {
                return null;
            }
            final SignalRow r = list.get(n);
            return new HiveKey(path, String.valueOf(n), List.of(), List.of(
                    v("Type", HIVE_VALUE_TYPE, SignalType.fromCode(r.type()).configKey()),
                    v("Value", HIVE_VALUE_VALUE, r.value()),
                    v("Weight", HIVE_VALUE_WEIGHT, fmt("%.3f", r.weight()))));
        });
    }

    private CompletableFuture<HiveKey> amendsOf(final HivePath path, final long id, final int itemDepth) {
        return storage.listAudit(id, PAGE, 0).thenApply(rows -> {
            final List<AuditRow> amends = rows.stream().filter(r -> "AMEND".equals(r.action())).toList();
            if (path.depth() == itemDepth) {
                final List<HiveChild> kids = new ArrayList<>(amends.size());
                for (final AuditRow r : amends) {
                    kids.add(new HiveChild(String.valueOf(r.id()), by(r.actor()), false));
                }
                return node(path, HIVE_NODE_AMENDS, kids, List.of(i("Count", HIVE_VALUE_COUNT, amends.size())));
            }
            return auditKeyOf(path, amends, num(path.seg(itemDepth)));
        });
    }

    private CompletableFuture<HiveKey> weavesOf(final HivePath path, final long id, final int itemDepth) {
        return storage.chainNodes(id).thenCompose(nodes -> {
            final List<SanctionView> children = nodes.stream().filter(v -> v.parentId() == id).toList();
            if (path.depth() == itemDepth) {
                final List<HiveChild> kids = new ArrayList<>(children.size());
                for (final SanctionView v : children) {
                    kids.add(new HiveChild(String.valueOf(v.id()), "#" + v.id() + "  " + measureText(v.measure()), false));
                }
                return done(node(path, HIVE_NODE_WEAVES, kids, List.of(i("Count", HIVE_VALUE_COUNT, children.size()))));
            }
            final long cid = num(path.seg(itemDepth));
            return storage.findSanction(cid).thenApply(v ->
                    v == null ? null : new HiveKey(path, "#" + cid, List.of(), sanctionValues(v)));
        });
    }

    private CompletableFuture<HiveKey> evidenceOf(final HivePath path, final long id, final int itemDepth) {
        return storage.listAllEvidence(id).thenApply(rows -> {
            if (path.depth() == itemDepth) {
                final List<HiveChild> kids = new ArrayList<>(rows.size());
                for (final EvidenceRow r : rows) {
                    // A record is told apart by its kind label when it has one, by its location otherwise.
                    kids.add(new HiveChild(String.valueOf(r.id()),
                            "#" + r.id() + "  " + (r.type().isEmpty() ? r.url() : r.type())
                                    + (r.onFile() ? "" : "  " + text(HIVE_TEXT_REMOVED)), false));
                }
                return node(path, HIVE_NODE_EVIDENCE, kids, List.of(i("Count", HIVE_VALUE_COUNT, rows.size())));
            }
            final long evidenceId = num(path.seg(itemDepth));
            for (final EvidenceRow r : rows) {
                if (r.id() == evidenceId) {
                    final List<HiveValue> vals = new ArrayList<>(List.of(
                            v("Url", HIVE_VALUE_URL, r.url()),
                            v("Type", HIVE_VALUE_TYPE, safe(r.type())),
                            v("AddedBy", HIVE_VALUE_ADDED_BY, r.addedBy()),
                            ts("Time", HIVE_VALUE_TIME, r.ts())));
                    // A removed record stays in the tree with the mark of its removal, so the file of a case shows what was withdrawn and by whom.
                    if (!r.onFile()) {
                        vals.add(ts("RemovedAt", HIVE_VALUE_REMOVED_AT, r.removedAt()));
                        vals.add(v("RemovedBy", HIVE_VALUE_REMOVED_BY, safe(r.removedBy())));
                    }
                    return new HiveKey(path, "#" + evidenceId, List.of(), vals);
                }
            }
            return null;
        });
    }

    private CompletableFuture<HiveKey> revisionsOf(final HivePath path, final long id, final int itemDepth) {
        return storage.listRevisions(id).thenApply(rows -> {
            if (path.depth() == itemDepth) {
                final List<HiveChild> kids = new ArrayList<>(rows.size());
                for (final RevisionRow r : rows) {
                    kids.add(new HiveChild(String.valueOf(r.id()),
                            WHEN.format(Instant.ofEpochMilli(r.ts())) + "  " + by(r.actor()), false));
                }
                return node(path, HIVE_NODE_REVISIONS, kids, List.of(i("Count", HIVE_VALUE_COUNT, rows.size())));
            }
            final long revisionId = num(path.seg(itemDepth));
            for (final RevisionRow r : rows) {
                if (r.id() != revisionId) {
                    continue;
                }
                // Every value is the state the amendment replaced, not the one it produced. The measure travels under its own value name: the client offers the lift control on a node that holds a value named Measure.
                return new HiveKey(path, "#" + revisionId, List.of(), List.of(
                        ts("Time", HIVE_VALUE_TIME, r.ts()),
                        v("Actor", HIVE_VALUE_ACTOR, r.actor()),
                        v("Rule", HIVE_VALUE_RULE, safe(r.rule())),
                        v("Reason", HIVE_VALUE_REASON, safe(r.reason())),
                        r.expiresAt() == 0L ? v("Expires", HIVE_VALUE_EXPIRES, text(HIVE_TEXT_NEVER))
                                : ts("Expires", HIVE_VALUE_EXPIRES, r.expiresAt()),
                        v("Provisions", HIVE_NODE_PROVISIONS, r.provisions().isEmpty() ? "-" : String.join(", ", r.provisions())),
                        flag("Provisional", HIVE_VALUE_PROVISIONAL, r.provisional()),
                        v("Credited", HIVE_VALUE_CREDITED, r.creditedMs() > 0L ? exact(r.creditedMs()) : "-"),
                        new HiveValue("PriorMeasure", text(HIVE_VALUE_MEASURE), ValueType.MEASURE,
                                measureText(r.measure()), r.measure(), null),
                        mask("Behaviour", HIVE_VALUE_BEHAVIOUR, r.behaviourMask()),
                        flag("InForce", HIVE_VALUE_IN_FORCE, r.active()),
                        r.startsAt() == 0L ? v("TermStart", HIVE_VALUE_TERM_START, "-")
                                : ts("TermStart", HIVE_VALUE_TERM_START, r.startsAt())));
            }
            return null;
        });
    }

    private CompletableFuture<HiveKey> trailOf(final HivePath path, final long id, final int itemDepth) {
        return storage.listAudit(id, PAGE, 0).thenApply(rows -> {
            if (path.depth() == itemDepth) {
                return node(path, HIVE_NODE_TRAIL, auditChildren(rows), List.of(i("Entries", HIVE_VALUE_ENTRIES, rows.size())));
            }
            return auditKeyOf(path, rows, num(path.seg(itemDepth)));
        });
    }

    // ----------------------------------------------------------------------
    // HKEY_APPEALS : Players / <appellant> / #<id>  and  Appeals / #<id>
    // ----------------------------------------------------------------------

    /** Resolves the appeals hive. */
    public CompletableFuture<HiveKey> appeals(final HivePath path) {
        if (path.depth() == 1) {
            return done(new HiveKey(path, HiveNames.APPEALS,
                    List.of(folder("Players", HIVE_NODE_PLAYERS), folder("Appeals", HIVE_NODE_APPEALS)), List.of()));
        }
        final String branch = path.seg(1);
        if (branch.equals("Players")) {
            return storage.listAppeals(PAGE, 0).thenApply(all -> {
                if (path.depth() == 2) {
                    final Set<String> people = new LinkedHashSet<>();
                    for (final AppealView a : all) {
                        people.add(a.appellant());
                    }
                    final List<HiveChild> kids = new ArrayList<>(people.size());
                    for (final String p : people) {
                        kids.add(plain(p));
                    }
                    return node(path, HIVE_NODE_PLAYERS, kids, List.of(i("Appellants", HIVE_VALUE_APPELLANTS, people.size())));
                }
                final String who = path.seg(2);
                final List<AppealView> mine = all.stream().filter(a -> who.equals(a.appellant())).toList();
                if (path.depth() == 3) {
                    final List<HiveChild> kids = new ArrayList<>(mine.size());
                    for (final AppealView a : mine) {
                        kids.add(new HiveChild(String.valueOf(a.id()), "#" + a.id() + "  " + appealStatus(a.status()), false));
                    }
                    return new HiveKey(path, who, kids, List.of(i("Count", HIVE_VALUE_COUNT, mine.size())));
                }
                final long id = num(path.seg(3));
                for (final AppealView a : mine) {
                    if (a.id() == id) {
                        return appealKey(path, a);
                    }
                }
                return null;
            });
        }
        if (branch.equals("Appeals")) {
            if (path.depth() == 2) {
                return storage.listAppeals(PAGE, 0).thenApply(all -> {
                    final List<HiveChild> kids = new ArrayList<>(all.size());
                    for (final AppealView a : all) {
                        kids.add(new HiveChild(String.valueOf(a.id()),
                                "#" + a.id() + "  " + a.appellant() + "  " + appealStatus(a.status()), false));
                    }
                    return node(path, HIVE_NODE_APPEALS, kids, List.of(i("Total", HIVE_VALUE_TOTAL, all.size())));
                });
            }
            final long id = num(path.seg(2));
            return storage.findAppeal(id).thenApply(a -> a == null ? null : appealKey(path, a));
        }
        return done(null);
    }

    // ----------------------------------------------------------------------
    // HKEY_AMENDS : Amends / <auditId>  and  Tracebacks / #<banId> / <auditId>
    // ----------------------------------------------------------------------

    /** Resolves the amends hive. */
    public CompletableFuture<HiveKey> amends(final HivePath path) {
        if (path.depth() == 1) {
            return done(new HiveKey(path, HiveNames.AMENDS,
                    List.of(folder("Amends", HIVE_NODE_AMENDS), folder("Tracebacks", HIVE_NODE_TRACEBACKS)), List.of()));
        }
        final String branch = path.seg(1);
        if (branch.equals("Amends")) {
            return storage.listAuditByAction("AMEND", PAGE, 0).thenApply(rows -> {
                if (path.depth() == 2) {
                    final List<HiveChild> kids = new ArrayList<>(rows.size());
                    for (final AuditRow r : rows) {
                        kids.add(new HiveChild(String.valueOf(r.id()),
                                (r.banId() == null ? "?" : "#" + r.banId()) + "  " + by(r.actor()), false));
                    }
                    return node(path, HIVE_NODE_AMENDS, kids, List.of(i("Count", HIVE_VALUE_COUNT, rows.size())));
                }
                return auditKeyOf(path, rows, num(path.seg(2)));
            });
        }
        if (branch.equals("Tracebacks")) {
            return storage.listAuditByAction("AMEND", 1000, 0).thenApply(rows -> {
                if (path.depth() == 2) {
                    final Set<Long> bans = new LinkedHashSet<>();
                    for (final AuditRow r : rows) {
                        if (r.banId() != null) {
                            bans.add(r.banId());
                        }
                    }
                    final List<HiveChild> kids = new ArrayList<>(bans.size());
                    for (final Long b : bans) {
                        kids.add(new HiveChild(String.valueOf(b), "#" + b, true));
                    }
                    return node(path, HIVE_NODE_TRACEBACKS, kids, List.of(i("Sanctions", HIVE_VALUE_SANCTIONS, bans.size())));
                }
                final long banId = num(path.seg(2));
                final List<AuditRow> history = rows.stream()
                        .filter(r -> r.banId() != null && r.banId() == banId).toList();
                if (path.depth() == 3) {
                    final List<HiveChild> kids = new ArrayList<>(history.size());
                    for (final AuditRow r : history) {
                        kids.add(new HiveChild(String.valueOf(r.id()), by(r.actor()), false));
                    }
                    return new HiveKey(path, "#" + banId, kids, List.of(i("Revisions", HIVE_VALUE_REVISIONS, history.size())));
                }
                return auditKeyOf(path, history, num(path.seg(3)));
            });
        }
        return done(null);
    }

    // ----------------------------------------------------------------------
    // HKEY_SYSTEM : Automata / <name> / Rules  and  Trail / <auditId>
    // ----------------------------------------------------------------------

    /** Resolves the system hive. */
    public CompletableFuture<HiveKey> system(final HivePath path) {
        if (path.depth() == 1) {
            return storage.stats().thenApply(st -> new HiveKey(path, HiveNames.SYSTEM,
                    List.of(folder("Automata", HIVE_NODE_AUTOMATA), folder("Trail", HIVE_NODE_TRAIL)),
                    List.of(
                            i("SchemaVersion", HIVE_VALUE_SCHEMA, storage.schemaVersion()),
                            v("Uptime", HIVE_VALUE_UPTIME, span(System.currentTimeMillis() - startMillis)),
                            i("SanctionsTotal", HIVE_VALUE_SANCTIONS_TOTAL, st.totalSanctions()),
                            i("SanctionsActive", HIVE_VALUE_SANCTIONS_ACTIVE, st.activeSanctions()),
                            i("AppealsPending", HIVE_VALUE_APPEALS_PENDING, st.pendingAppeals()),
                            i("Rules", HIVE_VALUE_RULES, st.totalRules()),
                            i("ArmedRules", HIVE_VALUE_BOUND_RULES, dispatch.ruleCount()))));
        }
        return switch (path.seg(1)) {
            case "Automata" -> automata(path);
            case "Trail" -> trail(path);
            default -> done(null);
        };
    }

    private CompletableFuture<HiveKey> trail(final HivePath path) {
        return storage.listAudit(null, PAGE, 0).thenApply(rows -> {
            if (path.depth() == 2) {
                return node(path, HIVE_NODE_TRAIL, auditChildren(rows), List.of(i("Entries", HIVE_VALUE_ENTRIES, rows.size())));
            }
            return auditKeyOf(path, rows, num(path.seg(2)));
        });
    }

    /**
     * Resolves the automaton subtree: the armed automata, their rules, and their recorded firings. Arming and breaker state are read from the live engine; counters and firings from the persisted firing log.
     */
    private CompletableFuture<HiveKey> automata(final HivePath path) {
        if (path.depth() == 2) {
            return storage.automatonStats(PAGE).thenApply(stats -> {
                final List<HiveChild> kids = new ArrayList<>();
                for (final String name : dispatch.automata()) {
                    // An open breaker outranks the arming mark: a tripped automaton fires nothing, whatever its posture.
                    final String mark = dispatch.isTripped(name) ? "  " + text(HIVE_TEXT_TRIPPED)
                            : dispatch.safety().isArmed(name) ? "" : "  " + text(HIVE_TEXT_TRIAL);
                    kids.add(new HiveChild(name, name + mark, true));
                }
                return node(path, HIVE_NODE_AUTOMATA, kids, List.of(
                        i("Automata", HIVE_VALUE_AUTOMATA, kids.size()),
                        i("ArmedRules", HIVE_VALUE_BOUND_RULES, dispatch.ruleCount()),
                        i("Recorded", HIVE_VALUE_RECORDED, stats.size())));
            });
        }
        final String automaton = path.seg(2);
        final List<ArmedRule> owned = dispatch.rulesOf(automaton);
        if (owned.isEmpty()) {
            return done(null);
        }
        if (path.depth() == 3) {
            return storage.automatonStats(PAGE).thenApply(stats -> {
                final List<HiveValue> vals = new ArrayList<>(8);
                vals.add(flag("Armed", HIVE_VALUE_LIVE, dispatch.safety().isArmed(automaton)));
                final long until = dispatch.trippedUntil(automaton);
                vals.add(v("Breaker", HIVE_VALUE_BREAKER, until == 0L ? text(HIVE_TEXT_CLOSED)
                        : until == Long.MAX_VALUE ? text(HIVE_TEXT_HELD)
                        : text(HIVE_TEXT_OPEN_UNTIL, Arg.s("when", relative(until, System.currentTimeMillis())))));
                vals.add(i("Rules", HIVE_VALUE_RULES, owned.size()));
                for (final AutomatonStat s : stats) {
                    if (s.automaton().equals(automaton)) {
                        vals.add(i("Issued", HIVE_VALUE_FIRED_ISSUED, s.issued()));
                        vals.add(i("DryRun", HIVE_VALUE_FIRED_TRIAL, s.dryRun()));
                        vals.add(i("Rejected", HIVE_VALUE_FIRED_REJECTED, s.rejected()));
                        vals.add(s.lastFired() == 0L ? v("LastFired", HIVE_VALUE_LAST_FIRED, text(HIVE_TEXT_NEVER))
                                : ts("LastFired", HIVE_VALUE_LAST_FIRED, s.lastFired()));
                        break;
                    }
                }
                return new HiveKey(path, automaton,
                        List.of(folder("Rules", HIVE_NODE_RULES), folder("Firings", HIVE_NODE_FIRINGS)), vals);
            });
        }
        return switch (path.seg(3)) {
            case "Rules" -> automatonRules(path, automaton, owned);
            case "Firings" -> automatonFirings(path, automaton);
            default -> done(null);
        };
    }

    private CompletableFuture<HiveKey> automatonRules(final HivePath path, final String automaton,
                                                      final List<ArmedRule> owned) {
        if (path.depth() == 4) {
            final List<HiveChild> kids = new ArrayList<>(owned.size());
            for (final ArmedRule r : owned) {
                kids.add(new HiveChild(r.plan().name(), r.plan().name() + "  "
                        + text(HIVE_TEXT_ON_EVENT, Arg.s("event", r.plan().primaryKind().name())), true));
            }
            return done(node(path, HIVE_NODE_RULES, kids, List.of(i("Rules", HIVE_VALUE_RULES, owned.size()))));
        }
        final String name = path.seg(4);
        for (final ArmedRule r : owned) {
            if (!r.plan().name().equals(name)) {
                continue;
            }
            return done(new HiveKey(path, name, List.of(), List.of(
                    v("Automaton", HIVE_VALUE_AUTOMATON, automaton),
                    v("Rule", HIVE_VALUE_RULE, name),
                    v("Events", HIVE_VALUE_EVENTS, eventList(r)),
                    v("Trigger", HIVE_VALUE_TRIGGER, triggerOf(r)),
                    i("Stages", HIVE_VALUE_STAGES, r.plan().eventKinds().length))));
        }
        return done(null);
    }

    private CompletableFuture<HiveKey> automatonFirings(final HivePath path, final String automaton) {
        return storage.listFirings(automaton, PAGE, 0).thenApply(rows -> {
            if (path.depth() == 4) {
                final List<HiveChild> kids = new ArrayList<>(rows.size());
                for (int n = 0; n < rows.size(); n++) {
                    final FiringRow f = rows.get(n);
                    kids.add(new HiveChild(String.valueOf(n),
                            f.rule() + "  " + decisionText(f.decision()) + "  " + f.event(), false));
                }
                return node(path, HIVE_NODE_FIRINGS, kids, List.of(i("Recorded", HIVE_VALUE_RECORDED, rows.size())));
            }
            final int n = (int) num(path.seg(4));
            if (n < 0 || n >= rows.size()) {
                return null;
            }
            final FiringRow f = rows.get(n);
            final List<HiveValue> vals = new ArrayList<>(7);
            vals.add(v("Rule", HIVE_VALUE_RULE, f.rule()));
            vals.add(v("Event", HIVE_VALUE_EVENT, f.event()));
            vals.add(coded("Decision", HIVE_VALUE_DECISION, decisionText(f.decision()), f.decision()));
            vals.add(flag("DryRun", HIVE_VALUE_TRIAL, f.dryRun()));
            vals.add(ts("Time", HIVE_VALUE_TIME, f.ts()));
            if (f.subject() != null) {
                vals.add(link("Subject", HIVE_VALUE_SUBJECT, offlineName(f.subject()), f.subject(), subjectPath(f.subject())));
            }
            if (f.banId() != null) {
                vals.add(v("Sanction", HIVE_VALUE_SANCTION, "#" + f.banId()));
            }
            return new HiveKey(path, String.valueOf(n), List.of(), vals);
        });
    }

    private static String eventList(final ArmedRule rule) {
        final StringBuilder sb = new StringBuilder(24);
        for (final EventKind k : rule.plan().eventKinds()) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(k.name());
        }
        return sb.toString();
    }

    /** Renders a trigger in a compact operator-readable form. */
    private String triggerOf(final ArmedRule rule) {
        return switch (rule.plan().trigger()) {
            case TriggerPlan.Atomic ignored -> text(HIVE_TEXT_ATOMIC);
            case TriggerPlan.Cooled cooled -> text(HIVE_TEXT_COOLED, Arg.s("span", exact(cooled.everyMs())));
            case TriggerPlan.Repeated rep -> text(HIVE_TEXT_REPEATED, Arg.n("count", rep.count()),
                    Arg.s("span", exact(rep.withinMs())), Arg.s("part", partOf(rep.part())));
            case TriggerPlan.Sequence seq -> text(HIVE_TEXT_SEQUENCE, Arg.n("count", seq.steps().length),
                    Arg.s("span", exact(seq.withinMs())), Arg.s("part", partOf(seq.part())));
        };
    }

    private String partOf(final TriggerPlan.Part part) {
        return switch (part.kind()) {
            case SUBJECT -> text(HIVE_TEXT_PER_SUBJECT);
            case GLOBAL -> text(HIVE_TEXT_PER_SERVER);
            case FIELD -> text(HIVE_TEXT_PER_FIELD, Arg.s("field", part.field()));
        };
    }

    private CompletableFuture<HiveKey> transcript(final HivePath path, final long id) {
        return storage.listTranscript(id).thenApply(rows -> node(path, HIVE_NODE_TRANSCRIPT, List.of(), List.of(
                i("Lines", HIVE_VALUE_LINES, rows.size()),
                new HiveValue("CSV", text(HIVE_VALUE_CONTENTS), ValueType.CSV,
                        text(HIVE_TEXT_OPEN_LINES, Arg.n("count", rows.size())), TranscriptCsv.render(rows), null))));
    }

    // ----------------------------------------------------------------------
    // Rationale
    // ----------------------------------------------------------------------

    private CompletableFuture<HiveKey> rationale(final HivePath path, final long id) {
        return storage.findTrace(id).thenApply(t -> {
            if (t == null) {
                return node(path, HIVE_NODE_RATIONALE, List.of(),
                        List.of(coded("Status", HIVE_VALUE_STATUS, text(HIVE_TEXT_UNRECORDED), "absent")));
            }
            final List<HiveValue> vals = new ArrayList<>(9);
            vals.add(coded("Status", HIVE_VALUE_STATUS, text(HIVE_TEXT_RECORDED), "recorded"));
            vals.add(i("PriorSanctions", HIVE_VALUE_PRIOR_SANCTIONS, t.priorSanctions()));
            vals.add(i("PriorWarnings", HIVE_VALUE_PRIOR_WARNINGS, t.priorWarnings()));
            vals.add(flag("InProbation", HIVE_VALUE_IN_PROBATION, t.inProbation()));
            vals.add(flag("Escalated", HIVE_VALUE_ESCALATED, t.escalated()));
            vals.add(t.ladderIndex() >= 0 ? i("LadderIndex", HIVE_VALUE_LADDER_INDEX, t.ladderIndex())
                    : v("LadderIndex", HIVE_VALUE_LADDER_INDEX, "-"));
            vals.add(v("BaseDuration", HIVE_VALUE_BASE_DURATION, term(t.baseMs())));
            vals.add(v("FinalDuration", HIVE_VALUE_FINAL_DURATION, term(t.finalMs())));
            vals.add(flag("WarnDowngrade", HIVE_VALUE_DOWNGRADED, t.warnDowngrade()));
            if (t.departure() != null) {
                vals.add(v("Departure", HIVE_VALUE_DEPARTURE, t.departure()));
            }
            if (t.creditedMs() > 0L) {
                vals.add(v("Credited", HIVE_VALUE_CREDITED, exact(t.creditedMs())));
            }
            return node(path, HIVE_NODE_RATIONALE, List.of(), vals);
        });
    }

    // ----------------------------------------------------------------------
    // HKEY_FINGERPRINTS
    // ----------------------------------------------------------------------

    /** Resolves the fingerprint forensic hive. */
    public CompletableFuture<HiveKey> fingerprints(final HivePath path) {
        if (path.depth() == 1) {
            return done(new HiveKey(path, HiveNames.FINGERPRINTS, List.of(
                    folder("ByType", HIVE_NODE_BY_TYPE), folder("Clusters", HIVE_NODE_CLUSTERS),
                    folder("Suspects", HIVE_NODE_SUSPECTS)), List.of()));
        }
        return switch (path.seg(1)) {
            case "ByType" -> byType(path);
            case "Clusters" -> clusters().thenApply(ci -> clustersOf(path, ci));
            case "Suspects" -> suspects(path);
            default -> done(null);
        };
    }

    private CompletableFuture<HiveKey> byType(final HivePath path) {
        if (path.depth() == 2) {
            final List<HiveChild> kids = new ArrayList<>();
            for (final SignalType t : SignalType.values()) {
                kids.add(plain(t.configKey()));
            }
            return done(node(path, HIVE_NODE_BY_TYPE, kids, List.of()));
        }
        final SignalType type = typeByKey(path.seg(2));
        if (type == null) {
            return done(null);
        }
        if (path.depth() == 3) {
            return storage.distinctSignalValues(type.code(), PAGE, 0).thenApply(values -> {
                final List<HiveChild> kids = new ArrayList<>(values.size());
                for (final String value : values) {
                    // A signal value may hold a slash or a colon, so it travels in the path as URL-safe base64 and is shown through its label.
                    kids.add(new HiveChild(encSeg(value), value, true));
                }
                return new HiveKey(path, type.configKey(), kids, List.of(i("Values", HIVE_VALUE_VALUES, values.size())));
            });
        }
        final String value = decSeg(path.seg(3));
        if (value.isEmpty()) {
            return done(null);
        }
        if (path.depth() == 4) {
            return done(new HiveKey(path, value, List.of(
                    folder("Accounts", HIVE_NODE_ACCOUNTS), folder("Sanctions", HIVE_NODE_SANCTIONS)),
                    List.of(v("Type", HIVE_VALUE_TYPE, type.configKey()), v("Value", HIVE_VALUE_VALUE, value))));
        }
        return switch (path.seg(4)) {
            case "Accounts" -> signalAccounts(path, type, value);
            case "Sanctions" -> signalSanctions(path, type, value);
            default -> done(null);
        };
    }

    private CompletableFuture<HiveKey> signalAccounts(final HivePath path, final SignalType type, final String value) {
        return storage.accountsForSignalValue(type.code(), value).thenApply(list -> {
            if (path.depth() == 5) {
                return node(path, HIVE_NODE_ACCOUNTS, accountChildren(list), List.of(i("Accounts", HIVE_VALUE_ACCOUNTS, list.size())));
            }
            final String uuid = path.seg(5);
            return list.contains(uuid) ? accountKey(path, uuid, List.of()) : null;
        });
    }

    private CompletableFuture<HiveKey> signalSanctions(final HivePath path, final SignalType type, final String value) {
        if (path.depth() == 5) {
            return storage.sanctionsForSignalValue(type.code(), value, PAGE, 0).thenApply(list -> {
                final List<HiveChild> kids = new ArrayList<>(list.size());
                for (final SanctionView v : list) {
                    kids.add(new HiveChild(String.valueOf(v.id()),
                            "#" + v.id() + "  " + measureText(v.measure()) + "  " + offlineName(v.uuid()), true));
                }
                return node(path, HIVE_NODE_SANCTIONS, kids, List.of(i("Sanctions", HIVE_VALUE_SANCTIONS, list.size())));
            });
        }
        final long id = num(path.seg(5));
        return storage.findSanction(id).thenApply(v -> {
            if (v == null) {
                return null;
            }
            final List<HiveValue> vals = new ArrayList<>(sanctionValues(v));
            vals.add(link("Case", HIVE_VALUE_CASE, text(HIVE_TEXT_OPEN_CASE), String.valueOf(v.id()), casesPath(v)));
            return new HiveKey(path, "#" + id, List.of(), vals);
        });
    }

    private HiveKey clustersOf(final HivePath path, final ClusterIndex ci) {
        if (path.depth() == 2) {
            final List<HiveChild> kids = new ArrayList<>(ci.clusterCount());
            for (final String rep : ci.reps()) {
                kids.add(new HiveChild(rep, text(HIVE_TEXT_CLUSTER, Arg.s("name", offlineName(rep)),
                        Arg.n("count", ci.members(rep).size())), true));
            }
            return node(path, HIVE_NODE_CLUSTERS, kids, List.of(
                    i("Clusters", HIVE_VALUE_CLUSTERS, ci.clusterCount()), i("Accounts", HIVE_VALUE_ACCOUNTS, ci.memberCount())));
        }
        final String rep = path.seg(2);
        if (!ci.hasCluster(rep)) {
            return null;
        }
        final List<String> members = ci.members(rep);
        if (path.depth() == 3) {
            return new HiveKey(path, offlineName(rep), List.of(folder("Members", HIVE_NODE_MEMBERS)), List.of(
                    i("Size", HIVE_VALUE_SIZE, members.size()),
                    v("Representative", HIVE_VALUE_REPRESENTATIVE, offlineName(rep)),
                    link("RepCase", HIVE_VALUE_REP_CASE, text(HIVE_TEXT_OPEN_CASE), rep, subjectPath(rep))));
        }
        if (!path.seg(3).equals("Members")) {
            return null;
        }
        if (path.depth() == 4) {
            return node(path, HIVE_NODE_MEMBERS, accountChildren(members), List.of(i("Members", HIVE_VALUE_MEMBERS, members.size())));
        }
        final String member = path.seg(4);
        return members.contains(member)
                ? accountKey(path, member, List.of(i("ClusterSize", HIVE_VALUE_CLUSTER_SIZE, members.size()))) : null;
    }

    private CompletableFuture<HiveKey> suspects(final HivePath path) {
        if (path.depth() == 2) {
            final List<HiveChild> kids = new ArrayList<>();
            for (final Player p : plugin.getServer().getOnlinePlayers()) {
                kids.add(new HiveChild(p.getUniqueId().toString(), p.getName(), true));
            }
            return done(node(path, HIVE_NODE_SUSPECTS, kids, List.of(i("Online", HIVE_VALUE_ONLINE, kids.size()))));
        }
        final String uuidStr = path.seg(2);
        final UUID uuid;
        try {
            uuid = UUID.fromString(uuidStr);
        } catch (final RuntimeException e) {
            return done(null);
        }
        final Player player = plugin.getServer().getPlayer(uuid);

        if (path.depth() == 3) {
            if (player != null && player.getAddress() != null && player.getAddress().getAddress() != null) {
                return fingerprint.scorePlayer(player).thenCombine(storage.coincidentAccounts(uuidStr),
                        (match, coincident) -> suspectKey(path, uuidStr, player, match, coincident.size()));
            }
            return storage.coincidentAccounts(uuidStr).thenApply(coincident ->
                    suspectKey(path, uuidStr, player, null, coincident.size()));
        }
        // The evidence branch is routed before the coincident guard below, which rejects every other segment.
        if (path.seg(3).equals("Evidence")) {
            return suspectEvidence(path, uuidStr, player);
        }
        if (!path.seg(3).equals("Coincident")) {
            return done(null);
        }
        return storage.coincidentAccounts(uuidStr).thenApply(list -> {
            if (path.depth() == 4) {
                return node(path, HIVE_NODE_COINCIDENT, accountChildren(list), List.of(i("Coincident", HIVE_VALUE_COINCIDENT, list.size())));
            }
            final String member = path.seg(4);
            return list.contains(member) ? accountKey(path, member, List.of()) : null;
        });
    }

    private HiveKey suspectKey(final HivePath path, final String uuidStr, final Player player,
                               final EvasionMatch match, final int coincidentCount) {
        final String name = player != null ? player.getName() : offlineName(uuidStr);
        final List<HiveValue> vals = new ArrayList<>(6);
        vals.add(v("Name", HIVE_VALUE_NAME, name));
        vals.add(v("UUID", HIVE_VALUE_UUID, uuidStr));
        vals.add(flag("Online", HIVE_VALUE_ONLINE, player != null));
        vals.add(i("Coincident", HIVE_VALUE_COINCIDENT, coincidentCount));
        if (match != null) {
            vals.add(new HiveValue("EvasionScore", text(HIVE_VALUE_EVASION_SCORE), ValueType.SCORE,
                    fmt("%.2f", match.score()), fmt("%.4f", match.score()), null));
            vals.add(link("MatchedBan", HIVE_VALUE_MATCHED, text(HIVE_TEXT_MATCHED,
                            Arg.s("name", offlineName(match.bannedUuid())), Arg.n("count", match.matchedSignals())),
                    match.bannedUuid(), subjectPath(match.bannedUuid())));
        }
        return new HiveKey(path, name,
                List.of(folder("Coincident", HIVE_NODE_COINCIDENT), folder("Evidence", HIVE_NODE_EVIDENCE)), vals);
    }

    private CompletableFuture<HiveKey> suspectEvidence(final HivePath path, final String uuidStr, final Player player) {
        // Evidence requires a live address to form a probe; an offline suspect yields a status row rather than an empty or absent node.
        if (player == null || player.getAddress() == null || player.getAddress().getAddress() == null) {
            return done(node(path, HIVE_NODE_EVIDENCE, List.of(),
                    List.of(coded("Status", HIVE_VALUE_STATUS, text(HIVE_TEXT_NO_PROBE), "no-probe"))));
        }
        // A diagnostic probe: no reverse-DNS, since the lookup would hold the request for a value the display does not need.
        final ProbeArrays probe = SignalCollector.probe(player.getAddress().getAddress(), player.getName(),
                fingerprint.engine().networkClassifier(), false);
        final long now = System.currentTimeMillis();

        return storage.matchingSignals(probe.types(), probe.values(), now).thenApply(rows -> {
            // The agreement set is restricted to this suspect's own stored signals, so the decomposition explains the self-match rather than a cross-match.
            final List<MatchingSignalRow> mine = rows.stream().filter(r -> r.uuid().equals(uuidStr)).toList();
            if (mine.isEmpty()) {
                return node(path, HIVE_NODE_EVIDENCE, List.of(),
                        List.of(coded("Status", HIVE_VALUE_STATUS, text(HIVE_TEXT_NO_SIGNALS), "no-signals")));
            }
            final MatchEvidence ev = fingerprint.engine().assessAccount(mine, probe, now);

            final List<HiveValue> vals = new ArrayList<>(ev.contributions().size() + 3);
            vals.add(new HiveValue("Probability", text(HIVE_VALUE_PROBABILITY), ValueType.SCORE,
                    fmt("%.4f", ev.probability()), fmt("%.4f", ev.probability()), null));
            vals.add(v("TotalBits", HIVE_VALUE_TOTAL_BITS, fmt("%.3f", ev.totalBits())));
            vals.add(v("PriorBits", HIVE_VALUE_PRIOR_BITS, fmt("%.3f", ev.priorBits())));

            // One row per signal under its configuration key, which is a technical name and carries no caption: the bit weight, the non-match likelihood u, the decay factor, and the compared value.
            for (final EvidenceContribution c : ev.contributions()) {
                vals.add(new HiveValue(SignalType.fromCode(c.type()).configKey(), null, ValueType.STRING,
                        text(HIVE_TEXT_SIGNAL, Arg.s("mark", c.agrees() ? "=" : "!="), Arg.s("bits", fmt("%+.3f", c.bits())),
                                Arg.s("u", fmt("%.4f", c.uFrequency())), Arg.s("decay", fmt("%.2f", c.decay())),
                                Arg.s("value", c.value())),
                        c.value(), null));
            }
            return node(path, HIVE_NODE_EVIDENCE, List.of(), vals);
        });
    }

    // ----------------------------------------------------------------------
    // Cluster cache
    // ----------------------------------------------------------------------

    private CompletableFuture<ClusterIndex> clusters() {
        final ClusterIndex cached = clusterCache;
        if (cached != null && System.currentTimeMillis() - cached.builtAt() < CLUSTER_TTL_MS) {
            return CompletableFuture.completedFuture(cached);
        }
        // One build runs at a time and every caller that finds it running shares its result. No lock is held while storage is read, so request threads never queue behind a monitor.
        final CompletableFuture<ClusterIndex> mine = new CompletableFuture<>();
        final CompletableFuture<ClusterIndex> running = clusterBuild.compareAndExchange(null, mine);
        if (running != null) {
            return running;
        }
        storage.listSignalLinks(CLUSTER_LINK_CAP).thenApply(links -> {
            // The edge-classification config and the corpus size that scales the soft-link weight are read from the engine without a storage round trip.
            final ClusterIndex built = ClusterIndex.build(links, fingerprint.engine().clusterConfig(),
                    fingerprint.engine().oracle().totalAccounts(), System.currentTimeMillis());
            clusterCache = built;
            return built;
        }).whenComplete((built, err) -> {
            // The slot is cleared before the waiters are completed: a caller arriving afterwards reads the fresh cache, and a failed build is retried by the next caller instead of being remembered.
            clusterBuild.set(null);
            if (err != null) {
                mine.completeExceptionally(err);
            } else {
                mine.complete(built);
            }
        });
        return mine;
    }

    // ----------------------------------------------------------------------
    // Shared keys and children
    // ----------------------------------------------------------------------

    private List<HiveValue> sanctionValues(final SanctionView v) {
        final List<HiveValue> out = new ArrayList<>(15);
        out.add(i("Id", HIVE_VALUE_ID, v.id()));
        out.add(new HiveValue("Measure", text(HIVE_VALUE_MEASURE), ValueType.MEASURE, measureText(v.measure()), v.measure(), null));
        out.add(v("Rule", HIVE_VALUE_RULE, v.rule() != null ? v.rule() : "-"));
        out.add(v("Reason", HIVE_VALUE_REASON, v.reason() != null ? v.reason() : "-"));
        // The persisted flag lags expiry until the sweep runs; the derived state keeps the reported status consistent with the reported expiry.
        out.add(coded("Status", HIVE_VALUE_STATUS, statusText(v), SanctionState.of(v, System.currentTimeMillis()).name()));
        out.add(ts("Issued", HIVE_VALUE_ISSUED, v.issuedAt()));
        out.add(v.expiresAt() == 0L ? v("Expires", HIVE_VALUE_EXPIRES, text(HIVE_TEXT_NEVER))
                : ts("Expires", HIVE_VALUE_EXPIRES, v.expiresAt()));
        if (v.startsAt() != 0L) {
            out.add(ts("TermStart", HIVE_VALUE_TERM_START, v.startsAt()));
        }
        out.add(mask("Behaviour", HIVE_VALUE_BEHAVIOUR, v.behaviourMask()));
        out.add(flag("Appealable", HIVE_VALUE_APPEALABLE, v.appealable() == 1));
        out.add(v("Origin", HIVE_VALUE_ORIGIN, v.layout() != null ? "::" + v.layout() : text(HIVE_TEXT_MANUAL)));
        out.add(v("Staff", HIVE_VALUE_STAFF, v.staff()));
        if (v.cosignBy() != null && !v.cosignBy().isEmpty()) {
            out.add(v("CosignBy", HIVE_VALUE_COSIGN_BY, v.cosignBy()));
        }
        // The deadline is shown only while it still means something: a lifted sanction keeps it merely as the mark that no signature was given.
        if (v.cosignUntil() != 0L && v.liftedAt() == 0L) {
            out.add(ts("CosignUntil", HIVE_VALUE_COSIGN_UNTIL, v.cosignUntil()));
        }
        if (v.parentId() != 0L) {
            out.add(v("Parent", HIVE_VALUE_PARENT, "#" + v.parentId()));
        }
        if (v.liftedAt() != 0L) {
            final LiftKind kind = LiftKind.fromCode(v.liftKind());
            out.add(ts("LiftedAt", HIVE_VALUE_LIFTED_AT, v.liftedAt()));
            out.add(v("LiftedBy", HIVE_VALUE_LIFTED_BY, safe(v.liftedBy())));
            out.add(coded("LiftKind", HIVE_VALUE_LIFT_KIND, text(MessageKey.liftKindKey(kind)), kind.name()));
        }
        return out;
    }

    private HiveKey appealKey(final HivePath path, final AppealView a) {
        return new HiveKey(path, "#" + a.id(), List.of(), List.of(
                i("Id", HIVE_VALUE_ID, a.id()),
                v("Sanction", HIVE_VALUE_SANCTION, "#" + a.banId()),
                v("Appellant", HIVE_VALUE_APPELLANT, a.appellant()),
                coded("Ground", HIVE_VALUE_GROUND, text(MessageKey.groundKey(AppealGround.parse(a.ground()))), a.ground()),
                v("Contested", HIVE_VALUE_CONTESTED, a.action()),
                v("Text", HIVE_VALUE_TEXT, a.text()),
                // The raw status stays the stored code: the client offers the verdict controls by it.
                coded("Status", HIVE_VALUE_STATUS, appealStatus(a.status()), a.status()),
                v("Verdict", HIVE_VALUE_VERDICT, safe(a.verdict())),
                v("Reviewer", HIVE_VALUE_REVIEWER, safe(a.reviewer())),
                ts("Created", HIVE_VALUE_CREATED, a.createdAt())));
    }

    /** Resolves one entry of an audit listing by identifier, or null when the listing does not hold it. */
    private HiveKey auditKeyOf(final HivePath path, final List<AuditRow> rows, final long auditId) {
        for (final AuditRow r : rows) {
            if (r.id() != auditId) {
                continue;
            }
            final List<HiveValue> vals = new ArrayList<>(5);
            vals.add(v("Action", HIVE_VALUE_ACTION, r.action()));
            vals.add(v("Actor", HIVE_VALUE_ACTOR, r.actor()));
            vals.add(ts("Time", HIVE_VALUE_TIME, r.ts()));
            vals.add(v("Detail", HIVE_VALUE_DETAIL, safe(r.detail())));
            if (r.banId() != null) {
                vals.add(v("Sanction", HIVE_VALUE_SANCTION, "#" + r.banId()));
            }
            return new HiveKey(path, String.valueOf(r.id()), List.of(), vals);
        }
        return null;
    }

    private static List<HiveChild> auditChildren(final List<AuditRow> rows) {
        final List<HiveChild> kids = new ArrayList<>(rows.size());
        for (final AuditRow r : rows) {
            kids.add(new HiveChild(String.valueOf(r.id()), r.action() + "  " + r.actor(), false));
        }
        return kids;
    }

    private List<HiveChild> accountChildren(final List<String> uuids) {
        final List<HiveChild> kids = new ArrayList<>(uuids.size());
        for (final String uuid : uuids) {
            kids.add(new HiveChild(uuid, offlineName(uuid), true));
        }
        return kids;
    }

    /** Builds the leaf describing one account, with a link into its case tree after any extra values. */
    private HiveKey accountKey(final HivePath path, final String uuid, final List<HiveValue> extra) {
        final List<HiveValue> vals = new ArrayList<>(4);
        vals.add(v("Name", HIVE_VALUE_NAME, offlineName(uuid)));
        vals.add(v("UUID", HIVE_VALUE_UUID, uuid));
        vals.addAll(extra);
        vals.add(link("Case", HIVE_VALUE_CASE, text(HIVE_TEXT_OPEN_CASE), uuid, subjectPath(uuid)));
        return new HiveKey(path, offlineName(uuid), List.of(), vals);
    }

    // ----------------------------------------------------------------------
    // Text
    // ----------------------------------------------------------------------

    /** Renders a key as plain text in the default locale. */
    private String text(final MessageKey key, final Arg... args) {
        return messages.plain((String) null, key, args);
    }

    private String by(final String actor) {
        return text(HIVE_TEXT_BY, Arg.s("actor", actor));
    }

    /** Renders a measure name for display; a name that matches no measure is shown as stored. */
    private String measureText(final String measureName) {
        final MessageKey key = MessageKey.measureKey(measureName);
        return key == null ? measureName : text(key);
    }

    private String statusText(final SanctionView v) {
        return switch (SanctionState.of(v, System.currentTimeMillis())) {
            case LIFTED -> text(STATUS_LIFTED, Arg.s("actor", safe(v.liftedBy())),
                    Arg.s("kind", text(MessageKey.liftKindKey(LiftKind.fromCode(v.liftKind())))));
            case ACTIVE -> text(STATUS_ACTIVE);
            case STAYED -> text(STATUS_STAYED);
            case SUSPENDED -> text(STATUS_SUSPENDED);
            case UNSIGNED -> text(STATUS_UNSIGNED);
            case EXPIRED -> text(STATUS_EXPIRED);
            case INACTIVE -> text(STATUS_INACTIVE);
        };
    }

    /** Renders a stored appeal status; a code this version does not know is shown as stored. */
    private String appealStatus(final String status) {
        return switch (status) {
            case "PENDING" -> text(HIVE_TEXT_PENDING);
            case "ACCEPTED" -> text(APPEAL_STATUS_ACCEPTED);
            case "DENIED" -> text(APPEAL_STATUS_DENIED);
            default -> status;
        };
    }

    /** Renders a stored firing disposition; a code this version does not know is shown as stored. */
    private String decisionText(final String decision) {
        return switch (decision) {
            case "ISSUED" -> text(HIVE_TEXT_ISSUED);
            case "DRY_RUN" -> text(HIVE_TEXT_TRIAL_RUN);
            case "REJECTED" -> text(HIVE_TEXT_REJECTED);
            default -> decision;
        };
    }

    /** Renders a traced term: a negative magnitude denotes the permanent term. */
    private String term(final long ms) {
        return messages.durationText(null, ms < 0L ? DurationSpec.PERMANENT : new DurationSpec(ms, false));
    }

    /** Renders a configured span in full. */
    private String exact(final long ms) {
        return messages.durationText(null, new DurationSpec(ms, false));
    }

    /** Renders an elapsed span to its two most significant units: an age reads as "3 d 4 h", not down to the second. */
    private String span(final long ms) {
        final long unit = ms >= 86_400_000L ? 3_600_000L : ms >= 3_600_000L ? 60_000L : 1_000L;
        return exact(Math.max(1_000L, ms / unit * unit));
    }

    private String relative(final long ts, final long now) {
        final long delta = now - ts;
        if (Math.abs(delta) < 1_000L) {
            return text(HIVE_TEXT_NOW);
        }
        return text(delta > 0L ? HIVE_TEXT_AGO : HIVE_TEXT_AHEAD, Arg.s("span", span(Math.abs(delta))));
    }

    private String offlineName(final String uuid) {
        try {
            return names.name(UUID.fromString(uuid));
        } catch (final RuntimeException e) {
            return uuid;
        }
    }

    private static String fmt(final String pattern, final double value) {
        return String.format(Locale.ROOT, pattern, value);
    }

    private static String safe(final String s) {
        return s == null || s.isEmpty() ? "-" : s;
    }

    // ----------------------------------------------------------------------
    // Builders
    // ----------------------------------------------------------------------

    /** A child whose name is data (an account, a staff name, a hive): shown as it is. */
    private static HiveChild plain(final String name) {
        return new HiveChild(name, null, true);
    }

    /** A child whose name is a technical path segment, shown under its localised label. */
    private HiveChild folder(final String name, final MessageKey label) {
        return new HiveChild(name, text(label), true);
    }

    private HiveKey node(final HivePath path, final MessageKey label, final List<HiveChild> kids,
                         final List<HiveValue> vals) {
        return new HiveKey(path, text(label), kids, vals);
    }

    private HiveValue v(final String name, final MessageKey label, final String value) {
        return new HiveValue(name, text(label), ValueType.STRING, value == null ? "-" : value, value, null);
    }

    private HiveValue i(final String name, final MessageKey label, final long value) {
        return new HiveValue(name, text(label), ValueType.INT, Long.toString(value), Long.toString(value), null);
    }

    private HiveValue flag(final String name, final MessageKey label, final boolean value) {
        return new HiveValue(name, text(label), ValueType.BOOL, text(value ? HIVE_TEXT_SET : HIVE_TEXT_UNSET),
                value ? "true" : "false", null);
    }

    /** A value drawn from a closed set: the display is localised, the raw form is the stored code. */
    private HiveValue coded(final String name, final MessageKey label, final String display, final String raw) {
        return new HiveValue(name, text(label), ValueType.ENUM, display, raw, null);
    }

    private HiveValue link(final String name, final MessageKey label, final String display, final String raw,
                           final String target) {
        return new HiveValue(name, text(label), ValueType.LINK, display, raw, target);
    }

    private HiveValue ts(final String name, final MessageKey label, final long value) {
        final String abs = WHEN.format(Instant.ofEpochMilli(value));
        return new HiveValue(name, text(label), ValueType.TIMESTAMP,
                abs + "  (" + relative(value, System.currentTimeMillis()) + ")", Long.toString(value), null);
    }

    private HiveValue mask(final String name, final MessageKey label, final long m) {
        final StringBuilder sb = new StringBuilder();
        for (final Behaviour b : Behaviour.values()) {
            if (b.in(m)) {
                if (sb.length() > 0) {
                    sb.append(", ");
                }
                sb.append(b.name());
            }
        }
        return new HiveValue(name, text(label), ValueType.MASK, sb.length() == 0 ? "-" : sb.toString(),
                Long.toString(m), null);
    }

    // ----------------------------------------------------------------------
    // Path helpers
    // ----------------------------------------------------------------------

    private static SignalType typeByKey(final String key) {
        for (final SignalType t : SignalType.values()) {
            if (t.configKey().equals(key)) {
                return t;
            }
        }
        return null;
    }

    private static String encSeg(final String s) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String decSeg(final String s) {
        try {
            return new String(Base64.getUrlDecoder().decode(s), StandardCharsets.UTF_8);
        } catch (final RuntimeException e) {
            return "";
        }
    }

    private static String casesPath(final SanctionView v) {
        return "/HKEY_CASES/Players/" + v.uuid() + "/Sanctions/" + v.measure() + "/" + v.staff() + "/" + v.id();
    }

    private static String subjectPath(final String uuid) {
        return "/HKEY_CASES/Players/" + uuid;
    }

    private static long num(final String s) {
        try {
            return Long.parseLong(s);
        } catch (final NumberFormatException e) {
            return -1L;
        }
    }

    private static CompletableFuture<HiveKey> done(final HiveKey k) {
        return CompletableFuture.completedFuture(k);
    }
}