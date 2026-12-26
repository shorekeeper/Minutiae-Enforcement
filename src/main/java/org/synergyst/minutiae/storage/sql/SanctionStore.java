package org.synergyst.minutiae.storage.sql;

import org.synergyst.minutiae.storage.ActiveBan;
import org.synergyst.minutiae.storage.AmendResult;
import org.synergyst.minutiae.storage.BehaviourRow;
import org.synergyst.minutiae.storage.Precedent;
import org.synergyst.minutiae.storage.RevisionRow;
import org.synergyst.minutiae.storage.SanctionRow;
import org.synergyst.minutiae.storage.SanctionView;
import org.synergyst.minutiae.storage.StatsRow;
import org.synergyst.minutiae.storage.Storage;
import org.synergyst.minutiae.storage.SweepResult;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * Sanction area of the relational storage: issuance, precedent, the lifecycle transitions, removal and reinstatement, and every read over the {@code bans} and {@code provisions} tables.
 *
 * <p>Each method implements the contract of the same-named method of {@link Storage}. The store holds no mutable state and is safe for concurrent use.
 */
final class SanctionStore {

    /** Columns of the sanction read projection, in the order {@link #readView} consumes them. */
    static final String COLUMNS =
            "id, uuid, layout, rule, reason, issued_at, expires_at, staff, measure, "
                    + "active, stayed, suspended, behaviour_mask, lifted_at, lifted_by, "
                    + "appealable, parent_id, lift_kind, issued_by, starts_at, cosign_until, cosign_by, provisional";

    /** Predicate suffix admitting only rows whose docket-expungement time is unset or still ahead; binds one timestamp. */
    private static final String VISIBLE = " AND (expunge_at = 0 OR expunge_at > ?)";

    /** Precedent aggregates: non-warning sanctions, warnings, and whether any probation window is open; binds one timestamp. */
    private static final String PRECEDENT_SUMS =
            "SUM(CASE WHEN measure = 'WARN' THEN 0 ELSE 1 END), "
                    + "SUM(CASE WHEN measure = 'WARN' THEN 1 ELSE 0 END), "
                    + "MAX(CASE WHEN probation_until > ? THEN 1 ELSE 0 END)";

    /** Predicate of rows that count toward precedent: confirmed, signed where a second signature was demanded, not vacated, not decayed; binds one timestamp. */
    private static final String COUNTED =
            "provisional = 0 AND cosign_until = 0 AND (lifted_at = 0 OR lift_kind <> 0) AND (decay_at = 0 OR decay_at > ?)";

    /** Body of the recursive expression enumerating a joinder chain downward from its root; binds the root identifier. */
    private static final String CHAIN =
            "WITH RECURSIVE chain(id) AS (SELECT id FROM bans WHERE id = ? "
                    + "UNION ALL SELECT b.id FROM bans b JOIN chain ON b.parent_id = chain.id) ";

    /** Predicate of rows a bulk removal affects: not yet removed and either in force or deferred. */
    private static final String LIFTABLE = "lifted_at = 0 AND (active = 1 OR stayed = 1 OR suspended = 1)";

    /** Separator of the cited provisions inside one revision; the grammar of rule identifiers admits no comma. */
    private static final String PROVISION_SEPARATOR = ",";

    /** Binds the leading parameters of a paged listing and returns the index of the next free parameter. */
    @FunctionalInterface
    private interface Binder {
        int bind(PreparedStatement ps) throws SQLException;
    }

    private final SqlSession session;

    SanctionStore(final SqlSession session) {
        this.session = session;
    }

    /**
     * Renders the predicate selecting sanctions that currently block connection: in force, not deferred by time, of a connection-blocking measure, and unexpired. The predicate binds exactly one parameter, the reference timestamp.
     *
     * @param alias the alias of the {@code bans} table in the enclosing query, or the empty string when the table is unaliased
     * @return the predicate text, without a leading conjunction
     */
    static String activeBlocking(final String alias) {
        // Every column is qualified explicitly: the predicate holds a parenthesised disjunction, so a prefix applied to the text as a whole would leave its second operand unqualified.
        final String p = alias.isEmpty() ? "" : alias + ".";
        return p + "active = 1 AND " + p + "stayed = 0 AND " + p + "measure IN ('SUSPENSION','CUSTODY') AND ("
                + p + "expires_at = 0 OR " + p + "expires_at > ?)";
    }

    // ----------------------------------------------------------------------
    // Issuance and precedent
    // ----------------------------------------------------------------------

    CompletableFuture<Long> persistSanction(final SanctionRow row, final List<String> extraProvisions) {
        return session.transact("sanction persist", c -> {
            final SanctionRow.Windows w = row.windows();
            final SanctionRow.Attribution by = row.attribution();
            final SanctionRow.Flags f = row.flags();
            // Each column is named beside its value, so the column list, the placeholders, and the binding come from one sequence. An absent name is stored as the empty string its column defaults to, never as NULL.
            final long id = Statements.insert("bans")
                    .set("uuid", row.uuid())
                    .set("subject_name", row.subjectName() == null ? "" : row.subjectName())
                    .set("layout", row.layout())
                    .set("rule", row.rule())
                    .set("reason", row.reason())
                    .set("measure", row.measure())
                    .set("issued_at", row.issuedAt())
                    .set("expires_at", row.expiresAt())
                    .set("annotations", row.annotations())
                    .set("behaviour_mask", row.behaviourMask())
                    .set("parent_id", row.parentId())
                    .set("server_id", row.serverId() == null ? "" : row.serverId())
                    .set("starts_at", w.startsAt())
                    .set("cosign_until", w.cosignUntil())
                    .set("stay_until", w.stayUntil())
                    .set("decay_at", w.decayAt())
                    .set("probation_until", w.probationUntil())
                    .set("suspend_until", w.suspendUntil())
                    .set("review_at", w.reviewAt())
                    .set("expunge_at", w.expungeAt())
                    .set("staff", by.staff())
                    .set("issued_by", by.issuedBy() == null ? "" : by.issuedBy())
                    .set("link", by.link())
                    .set("active", f.active())
                    .set("stayed", f.stayed())
                    .set("suspended", f.suspended())
                    .set("provisional", f.provisional())
                    .set("appealable", f.appealable())
                    .execute(c);
            // The provisions share the transaction of the row: a sanction is never visible with half of its cited rules.
            if (!extraProvisions.isEmpty() && id > 0L) {
                insertProvisions(c, id, extraProvisions);
            }
            return id;
        });
    }

    CompletableFuture<Precedent> precedent(final String uuid, final String rule, final long now) {
        // A sanction that cites no rule has no rule-scoped history to consult.
        if (rule == null) {
            return CompletableFuture.completedFuture(Precedent.NONE);
        }
        return session.call("precedent query", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT " + PRECEDENT_SUMS + " FROM bans WHERE uuid = ? AND rule = ? AND " + COUNTED)) {
                ps.setLong(1, now);
                ps.setString(2, uuid);
                ps.setString(3, rule);
                ps.setLong(4, now);
                final Precedent found = SqlSession.first(ps, SanctionStore::readPrecedent);
                return found != null ? found : Precedent.NONE;
            }
        });
    }

    CompletableFuture<Precedent> chainPrecedent(final long nodeId, final long now) {
        return session.call("chain precedent query", c -> {
            // The chain is counted from its root, so a sanction woven under any member sees the whole case.
            final long root = chainRoot(c, nodeId);
            try (final PreparedStatement ps = c.prepareStatement(
                    CHAIN + "SELECT " + PRECEDENT_SUMS + " FROM bans WHERE id IN (SELECT id FROM chain) AND " + COUNTED)) {
                ps.setLong(1, root);
                ps.setLong(2, now);
                ps.setLong(3, now);
                final Precedent found = SqlSession.first(ps, SanctionStore::readPrecedent);
                return found != null ? found : Precedent.NONE;
            }
        });
    }

    // ----------------------------------------------------------------------
    // Lifecycle transitions
    // ----------------------------------------------------------------------

    CompletableFuture<Integer> cosignSanction(final long id, final String actor, final long at) {
        return session.transact("second signature", c -> {
            final String issuer;
            try (final PreparedStatement ps = c.prepareStatement("SELECT issued_by, staff FROM bans WHERE id = ?")) {
                ps.setLong(1, id);
                issuer = SqlSession.first(ps, rs -> {
                    final String by = rs.getString(1);
                    return by == null || by.isEmpty() ? rs.getString(2) : by;
                });
            }
            if (issuer == null) {
                return 0;
            }
            final int rows;
            // The guards make the update the arbiter: of two concurrent signers one succeeds, a passed deadline admits nobody, and the issuer is refused here even if a caller forgot to refuse. A sanction its own deferral still holds back stays out of force.
            try (final PreparedStatement ps = c.prepareStatement(
                    "UPDATE bans SET cosign_by = ?, cosign_until = 0, "
                            + "active = CASE WHEN stayed = 1 OR suspended = 1 THEN 0 "
                            + "WHEN expires_at <> 0 AND expires_at <= ? THEN 0 ELSE 1 END "
                            + "WHERE id = ? AND lifted_at = 0 AND cosign_until > ? AND issued_by <> ?")) {
                ps.setString(1, actor);
                ps.setLong(2, at);
                ps.setLong(3, id);
                ps.setLong(4, at);
                ps.setString(5, actor);
                rows = ps.executeUpdate();
            }
            // The entry names the first signer in its detail and the second as its actor, so the trail holds both.
            if (rows > 0) {
                AuditStore.append(c, id, "COSIGN", actor, at, "issued by " + issuer);
            }
            return rows;
        });
    }

    CompletableFuture<List<SanctionView>> claimUnsigned(final long now, final String actor, final int limit) {
        return session.transact("unsigned sanction claim", c -> {
            final List<SanctionView> lapsed;
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS + " FROM bans WHERE cosign_until <> 0 AND cosign_until <= ? AND lifted_at = 0 "
                            + "ORDER BY cosign_until ASC LIMIT ?")) {
                ps.setLong(1, now);
                ps.setInt(2, limit);
                lapsed = SqlSession.collect(ps, SanctionStore::readView);
            }
            // An unsigned sanction is vacated rather than merely dropped: it never took effect, so it must leave precedent. The deadline stays on the row as the mark that no signature was given.
            try (final PreparedStatement vacate = c.prepareStatement(
                    "UPDATE bans SET active = 0, stayed = 0, suspended = 0, lifted_at = ?, lifted_by = ?, "
                            + "lift_reason = 'second signature not given', lift_kind = 0 WHERE id = ? AND lifted_at = 0")) {
                for (final SanctionView v : lapsed) {
                    vacate.setLong(1, now);
                    vacate.setString(2, actor);
                    vacate.setLong(3, v.id());
                    vacate.executeUpdate();
                    AuditStore.append(c, v.id(), "COSIGN_LAPSE", actor, now, null);
                }
            }
            return lapsed;
        });
    }

    CompletableFuture<Long> recentUnderRule(final String uuid, final String rule, final long since) {
        return session.call("recent sanction query", c -> {
            // A lifted sanction does not stand in the way: issuing again after a removal corrects a mistake, it does not sanction one act twice.
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT id FROM bans WHERE uuid = ? AND rule = ? AND lifted_at = 0 AND issued_at > ? "
                            + "ORDER BY id DESC LIMIT 1")) {
                ps.setString(1, uuid);
                ps.setString(2, rule);
                ps.setLong(3, since);
                final Long id = SqlSession.first(ps, rs -> rs.getLong(1));
                return id == null ? 0L : id;
            }
        });
    }

    CompletableFuture<Long> latestExpiry(final String uuid, final String measure, final long now) {
        return session.call("latest expiry query", c -> {
            // The active flag already excludes lifted and deferred rows; the bound on the expiry excludes terms that ran out before the sweep cleared the flag, and terms that never end.
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT COALESCE(MAX(expires_at), 0) FROM bans "
                            + "WHERE uuid = ? AND measure = ? AND active = 1 AND expires_at > ?")) {
                ps.setString(1, uuid);
                ps.setString(2, measure);
                ps.setLong(3, now);
                final Long until = SqlSession.first(ps, rs -> rs.getLong(1));
                return until == null ? 0L : until;
            }
        });
    }

    CompletableFuture<Integer> activateStays(final String uuid, final long now) {
        return session.call("stay activation", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "UPDATE bans SET active = 1, stayed = 0 WHERE uuid = ? AND stayed = 1 AND stay_until > ? AND cosign_until = 0")) {
                ps.setString(1, uuid);
                ps.setLong(2, now);
                return ps.executeUpdate();
            }
        });
    }

    CompletableFuture<Integer> activateSuspended(final String uuid, final String rule, final long now) {
        // A suspended sentence is activated by a further sanction under the same rule; without a rule there is nothing to match.
        if (rule == null) {
            return CompletableFuture.completedFuture(0);
        }
        return session.call("suspended activation", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "UPDATE bans SET active = 1, suspended = 0 "
                            + "WHERE uuid = ? AND rule = ? AND suspended = 1 AND suspend_until > ? AND measure <> 'WARN' AND cosign_until = 0")) {
                ps.setString(1, uuid);
                ps.setString(2, rule);
                ps.setLong(3, now);
                return ps.executeUpdate();
            }
        });
    }

    CompletableFuture<SweepResult> deactivateExpired(final long now) {
        // The three transitions are idempotent and share one transaction, so sweeps from several instances converge and a reader never sees one applied without the others.
        return session.transact("expiry sweep", c -> new SweepResult(
                stamped(c, "UPDATE bans SET active = 0 WHERE active = 1 AND expires_at <> 0 AND expires_at <= ?", now),
                stamped(c, "UPDATE bans SET stayed = 0 WHERE stayed = 1 AND stay_until <> 0 AND stay_until <= ?", now),
                stamped(c, "UPDATE bans SET suspended = 0 WHERE suspended = 1 AND suspend_until <> 0 "
                        + "AND suspend_until <= ?", now)));
    }

    CompletableFuture<ActiveBan> activeConnectionBan(final String uuid, final long now) {
        return session.call("active ban query", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT measure, reason, expires_at, behaviour_mask, id, appealable FROM bans "
                            + "WHERE uuid = ? AND " + activeBlocking("")
                            // A sanction that never expires is stored with a zero expiry and would sort last; it outlasts every dated one, so it is the one the refused player is shown.
                            + " ORDER BY CASE WHEN expires_at = 0 THEN 1 ELSE 0 END DESC, expires_at DESC LIMIT 1")) {
                ps.setString(1, uuid);
                ps.setLong(2, now);
                return SqlSession.first(ps, rs -> new ActiveBan(rs.getString(1), rs.getString(2),
                        rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getInt(6) != 0));
            }
        });
    }

    CompletableFuture<List<BehaviourRow>> activeBehaviours(final String uuid, final long now) {
        return session.call("active behaviours query", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT behaviour_mask, expires_at, reason FROM bans "
                            + "WHERE uuid = ? AND active = 1 AND stayed = 0 AND behaviour_mask <> 0 "
                            + "AND (expires_at = 0 OR expires_at > ?)")) {
                ps.setString(1, uuid);
                ps.setLong(2, now);
                return SqlSession.collect(ps, rs -> new BehaviourRow(rs.getLong(1), rs.getLong(2), rs.getString(3)));
            }
        });
    }

    CompletableFuture<List<SanctionView>> claimReviewDue(final long now, final int limit) {
        return session.transact("review claim", c -> {
            final List<SanctionView> due;
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS + " FROM bans WHERE review_at > 0 AND review_at <= ? "
                            + "ORDER BY review_at ASC LIMIT ?")) {
                ps.setLong(1, now);
                ps.setInt(2, limit);
                due = SqlSession.collect(ps, SanctionStore::readView);
            }
            // The mark is cleared in the transaction that read it, so a claimed sanction is never claimed again by a concurrent or later poll.
            if (!due.isEmpty()) {
                try (final PreparedStatement clear = c.prepareStatement("UPDATE bans SET review_at = 0 WHERE id = ?")) {
                    for (final SanctionView v : due) {
                        clear.setLong(1, v.id());
                        clear.addBatch();
                    }
                    clear.executeBatch();
                }
            }
            return due;
        });
    }

    // ----------------------------------------------------------------------
    // Amendment
    // ----------------------------------------------------------------------

    CompletableFuture<AmendResult> amendSanction(final long id, final String rule, final String reason,
                                                 final Long expiresAt, final List<String> counts,
                                                 final String actor, final long now) {
        return session.transact("amend", c -> {
            final String uuid;
            final String oldRule;
            final String oldReason;
            final String measure;
            final long oldExpires;
            final long mask;
            final long termStart;
            final long startsAt;
            final boolean wasActive;
            final boolean wasProvisional;
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT uuid, rule, reason, expires_at, measure, behaviour_mask, issued_at, starts_at, active, provisional "
                            + "FROM bans WHERE id = ?")) {
                ps.setLong(1, id);
                try (final ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return new AmendResult(false, "", null, null, 0L, 0L, AmendResult.Changes.NONE);
                    }
                    uuid = rs.getString(1);
                    oldRule = rs.getString(2);
                    oldReason = rs.getString(3);
                    oldExpires = rs.getLong(4);
                    measure = rs.getString(5);
                    mask = rs.getLong(6);
                    // A term appended to another runs from its recorded start; every other term runs from the issue time.
                    final long started = rs.getLong(8);
                    termStart = started != 0L ? started : rs.getLong(7);
                    startsAt = started;
                    wasActive = rs.getInt(9) != 0;
                    wasProvisional = rs.getInt(10) != 0;
                }
            }

            final StringBuilder diff = new StringBuilder(48);
            // Only the fields that differ from the stored row are assigned, so an amendment that restates the current values writes nothing and is recorded as "no changes".
            final Statements.Update update = Statements.update("bans");
            final boolean ruleChanged = rule != null && !rule.equals(oldRule);
            final boolean reasonChanged = reason != null && !reason.equals(oldReason);
            if (ruleChanged) {
                update.set("rule", rule);
                diff.append("rule '").append(oldRule).append("'->'").append(rule).append("' ");
            }
            if (reasonChanged) {
                update.set("reason", reason);
                diff.append("reason changed ");
            }
            long newExpires = oldExpires;
            if (expiresAt != null && expiresAt != oldExpires) {
                update.set("expires_at", expiresAt.longValue());
                newExpires = expiresAt;
                diff.append("expiry ").append(oldExpires).append("->").append(expiresAt).append(' ');
            }
            // The state the amendment replaces is recorded before anything is written. An amendment that restates the current values changes nothing and records nothing; one that confirms a provisional hold changes the hold and is recorded.
            if (!update.isEmpty() || !counts.isEmpty() || wasProvisional) {
                snapshot(c, id, actor, now, oldRule, oldReason, oldExpires, wasProvisional, measure, mask, wasActive, startsAt);
            }
            if (!update.isEmpty()) {
                update.execute(c, "id = ?", id);
            }

            // The amended term keeps its origin, so the time already spent under the sanction counts toward it. The amount is recorded with the decision trace; a term that ran out before the amendment is credited up to its former end, and one that has not begun is credited nothing.
            final long ranUntil = oldExpires != 0L && oldExpires < now ? oldExpires : now;
            final long credited = newExpires != oldExpires ? Math.max(0L, ranUntil - termStart) : 0L;
            if (newExpires != oldExpires) {
                try (final PreparedStatement credit = c.prepareStatement(
                        "UPDATE sanction_trace SET credited_ms = ? WHERE ban_id = ?")) {
                    credit.setLong(1, credited);
                    credit.setLong(2, id);
                    credit.executeUpdate();
                }
                // A term shortened here may be one that others were appended to.
                advance(c, uuid, measure, now);
            }

            // Cited provisions are replaced as a set: an amendment states the complete new list rather than a delta.
            if (!counts.isEmpty()) {
                try (final PreparedStatement del = c.prepareStatement("DELETE FROM provisions WHERE ban_id = ?")) {
                    del.setLong(1, id);
                    del.executeUpdate();
                }
                insertProvisions(c, id, counts);
                diff.append("counts=").append(counts.size()).append(' ');
            }

            // An amendment is the staff decision that confirms a provisional hold: from here on the record is an ordinary sanction and counts toward precedent.
            final boolean confirmed;
            try (final PreparedStatement confirm = c.prepareStatement(
                    "UPDATE bans SET provisional = 0, appeal_reopened_at = ? WHERE id = ? AND provisional = 1")) {
                // The confirmation starts a new appeal round in the statement that clears the flag: what was filed against the hold does not count against the decision that replaces it. The appealability flag is left as it is.
                confirm.setLong(1, now);
                confirm.setLong(2, id);
                confirmed = confirm.executeUpdate() > 0;
                if (confirmed) {
                    diff.append("provisional hold confirmed ");
                }
            }

            // The audit detail stays canonical and unlocalised; the structured form lets the caller report the same facts in the recipient's language.
            final String detail = diff.length() == 0 ? "no changes" : diff.toString().trim();
            AuditStore.append(c, id, "AMEND", actor, now, detail);
            return new AmendResult(true, detail, uuid, measure, newExpires, mask, new AmendResult.Changes(
                    ruleChanged ? oldRule : null, ruleChanged ? rule : null, reasonChanged, newExpires != oldExpires,
                    oldExpires, newExpires, counts.size(), confirmed, credited));
        });
    }

    // ----------------------------------------------------------------------
    // Removal and reinstatement
    // ----------------------------------------------------------------------

    CompletableFuture<Integer> liftSanction(final long id, final String actor, final long at, final String reason,
                                            final int liftKind, final long probationUntil) {
        return session.transact("sanction lift", c -> {
            final int rows;
            // The guard on lifted_at makes the update a compare-and-set: of two concurrent removals exactly one affects the row. A zero probation leaves any existing window untouched.
            try (final PreparedStatement ps = c.prepareStatement(
                    "UPDATE bans SET active = 0, stayed = 0, lifted_at = ?, lifted_by = ?, lift_reason = ?, lift_kind = ?, "
                            + "probation_until = CASE WHEN ? > 0 THEN ? ELSE probation_until END "
                            + "WHERE id = ? AND lifted_at = 0")) {
                ps.setLong(1, at);
                ps.setString(2, actor);
                ps.setString(3, reason);
                ps.setInt(4, liftKind);
                ps.setLong(5, probationUntil);
                ps.setLong(6, probationUntil);
                ps.setLong(7, id);
                rows = ps.executeUpdate();
            }
            if (rows > 0) {
                AuditStore.append(c, id, "LIFT", actor, at, reason);
                advanceAfter(c, id, at);
            }
            return rows;
        });
    }

    CompletableFuture<Integer> countLiftable(final Storage.BulkCriterion criterion, final String value) {
        final String predicate = bulkPredicate(criterion);
        return session.call("bulk lift count", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM bans WHERE " + predicate + " AND " + LIFTABLE)) {
                bindBulk(ps, 1, criterion, value);
                return SqlSession.scalar(ps);
            }
        });
    }

    CompletableFuture<Integer> bulkLift(final Storage.BulkCriterion criterion, final String value,
                                        final String actor, final long at, final String reason) {
        final String predicate = bulkPredicate(criterion);
        return session.transact("bulk lift", c -> {
            // The subjects and measures about to be affected are read before the update: afterwards the lifted rows no longer match the predicate that would find them.
            final List<String[]> affected;
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT DISTINCT uuid, measure FROM bans WHERE " + predicate + " AND " + LIFTABLE)) {
                bindBulk(ps, 1, criterion, value);
                affected = SqlSession.collect(ps, rs -> new String[]{rs.getString(1), rs.getString(2)});
            }
            final int rows;
            // Suspended sentences are cleared alongside the active and stayed flags: an amnesty covers pending activation as much as live effect.
            try (final PreparedStatement ps = c.prepareStatement(
                    "UPDATE bans SET active = 0, stayed = 0, suspended = 0, "
                            + "lifted_at = ?, lifted_by = ?, lift_reason = ?, lift_kind = 0 "
                            + "WHERE " + predicate + " AND " + LIFTABLE)) {
                ps.setLong(1, at);
                ps.setString(2, actor);
                ps.setString(3, reason);
                bindBulk(ps, 4, criterion, value);
                rows = ps.executeUpdate();
            }
            // One aggregate entry records the operation; per-sanction entries would bury the trail under a criterion-wide action.
            if (rows > 0) {
                for (final String[] pair : affected) {
                    advance(c, pair[0], pair[1], at);
                }
                AuditStore.append(c, null, "BULK_LIFT", actor, at,
                        criterion.name().toLowerCase(Locale.ROOT) + "=" + value + " count=" + rows
                                + (reason != null ? " reason=" + reason : ""));
            }
            return rows;
        });
    }

    CompletableFuture<Integer> unliftSanction(final long id, final String actor, final long at, final String reason) {
        return session.transact("sanction unlift", c -> {
            final int rows;
            // The active flag is recomputed from present state rather than restored: an instantaneous measure and a term that ran out while the sanction was removed both stay inactive.
            try (final PreparedStatement ps = c.prepareStatement(
                    "UPDATE bans SET lifted_at = 0, lifted_by = NULL, lift_reason = NULL, lift_kind = 0, "
                            + "active = CASE WHEN measure IN ('WARN','CENSURE','KICK') THEN 0 WHEN cosign_until <> 0 THEN 0 "
                            + "WHEN expires_at <> 0 AND expires_at <= ? THEN 0 ELSE 1 END "
                            + "WHERE id = ? AND lifted_at <> 0")) {
                ps.setLong(1, at);
                ps.setLong(2, id);
                rows = ps.executeUpdate();
            }
            if (rows > 0) {
                AuditStore.append(c, id, "UNLIFT", actor, at, reason);
            }
            return rows;
        });
    }

    // ----------------------------------------------------------------------
    // Reads
    // ----------------------------------------------------------------------

    CompletableFuture<SanctionView> findSanction(final long id) {
        return session.call("sanction lookup", c -> {
            try (final PreparedStatement ps = c.prepareStatement("SELECT " + COLUMNS + " FROM bans WHERE id = ?")) {
                ps.setLong(1, id);
                return SqlSession.first(ps, SanctionStore::readView);
            }
        });
    }

    CompletableFuture<SanctionView> findVisibleSanction(final long id) {
        return session.call("visible sanction lookup", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS + " FROM bans WHERE id = ?" + VISIBLE)) {
                ps.setLong(1, id);
                ps.setLong(2, System.currentTimeMillis());
                return SqlSession.first(ps, SanctionStore::readView);
            }
        });
    }

    CompletableFuture<List<SanctionView>> listSanctions(final String uuid, final int limit, final int offset,
                                                        final boolean includeExpunged) {
        if (includeExpunged) {
            return page("WHERE uuid = ?", limit, offset, ps -> {
                ps.setString(1, uuid);
                return 2;
            });
        }
        // One reference time serves the whole page, so a row cannot cross its expungement time between the predicate and the read.
        final long now = System.currentTimeMillis();
        return page("WHERE uuid = ?" + VISIBLE, limit, offset, ps -> {
            ps.setString(1, uuid);
            ps.setLong(2, now);
            return 3;
        });
    }

    CompletableFuture<Integer> countSanctions(final String uuid, final boolean includeExpunged) {
        return session.call("sanction count", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM bans WHERE uuid = ?" + (includeExpunged ? "" : VISIBLE))) {
                ps.setString(1, uuid);
                if (!includeExpunged) {
                    ps.setLong(2, System.currentTimeMillis());
                }
                return SqlSession.scalar(ps);
            }
        });
    }

    CompletableFuture<List<SanctionView>> listByStaff(final String staff, final int limit, final int offset) {
        return page("WHERE staff = ?", limit, offset, ps -> {
            ps.setString(1, staff);
            return 2;
        });
    }

    CompletableFuture<List<SanctionView>> listByRule(final String rule, final int limit, final int offset) {
        return page("WHERE rule = ?", limit, offset, ps -> {
            ps.setString(1, rule);
            return 2;
        });
    }

    CompletableFuture<List<SanctionView>> listRecent(final int limit, final int offset) {
        return page("", limit, offset, ps -> 1);
    }

    CompletableFuture<List<SanctionView>> sanctionsForSignalValue(final int type, final String value,
                                                                  final int limit, final int offset) {
        return page("WHERE id IN (SELECT ban_id FROM signals WHERE type = ? AND value = ?)", limit, offset, ps -> {
            ps.setInt(1, type);
            ps.setString(2, value);
            return 3;
        });
    }

    CompletableFuture<List<SanctionView>> chainNodes(final long anyId) {
        return session.call("chain listing", c -> {
            final long root = chainRoot(c, anyId);
            try (final PreparedStatement ps = c.prepareStatement(
                    CHAIN + "SELECT " + COLUMNS + " FROM bans WHERE id IN (SELECT id FROM chain) ORDER BY id")) {
                ps.setLong(1, root);
                return SqlSession.collect(ps, SanctionStore::readView);
            }
        });
    }

    CompletableFuture<List<String>> distinctSubjects(final int limit, final int offset) {
        return session.call("distinct subject listing", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT uuid FROM bans GROUP BY uuid ORDER BY MAX(id) DESC LIMIT ? OFFSET ?")) {
                ps.setInt(1, limit);
                ps.setInt(2, offset);
                return SqlSession.collect(ps, rs -> rs.getString(1));
            }
        });
    }

    CompletableFuture<List<String>> listProvisions(final long banId) {
        return session.call("provision listing", c -> {
            try (final PreparedStatement ps = c.prepareStatement("SELECT rule FROM provisions WHERE ban_id = ?")) {
                ps.setLong(1, banId);
                return SqlSession.collect(ps, rs -> rs.getString(1));
            }
        });
    }

    CompletableFuture<List<RevisionRow>> listRevisions(final long banId) {
        return session.call("revision listing", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT id, ban_id, ts, actor, rule, reason, expires_at, provisions, provisional, credited_ms, "
                            + "measure, behaviour_mask, active, starts_at FROM sanction_revision WHERE ban_id = ? ORDER BY id")) {
                ps.setLong(1, banId);
                return SqlSession.collect(ps, rs -> {
                    final String cited = rs.getString(8);
                    return new RevisionRow(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getString(5),
                            rs.getString(6), rs.getLong(7),
                            cited == null || cited.isEmpty() ? List.of() : List.of(cited.split(PROVISION_SEPARATOR)),
                            rs.getInt(9) != 0, rs.getLong(10), rs.getString(11), rs.getLong(12), rs.getInt(13) != 0,
                            rs.getLong(14));
                });
            }
        });
    }

    CompletableFuture<StatsRow> stats() {
        return session.call("stats query", c -> {
            try (final Statement st = c.createStatement()) {
                int total = 0;
                int active = 0;
                try (final ResultSet rs = st.executeQuery(
                        "SELECT COUNT(*), SUM(CASE WHEN active = 1 THEN 1 ELSE 0 END) FROM bans")) {
                    if (rs.next()) {
                        total = rs.getInt(1);
                        active = rs.getInt(2);
                    }
                }
                return new StatsRow(total, active,
                        counted(st, "SELECT COUNT(*) FROM appeals WHERE status = 'PENDING'"),
                        counted(st, "SELECT COUNT(*) FROM rules_cache"));
            }
        });
    }

    // ----------------------------------------------------------------------
    // Helpers
    // ----------------------------------------------------------------------

    /** Executes a paged listing, most recent first. The predicate text is assembled from constants; the binder binds its parameters. */
    private CompletableFuture<List<SanctionView>> page(final String where, final int limit, final int offset,
                                                       final Binder binder) {
        final String sql = "SELECT " + COLUMNS + " FROM bans " + (where.isEmpty() ? "" : where + " ")
                + "ORDER BY id DESC LIMIT ? OFFSET ?";
        return session.call("sanction listing", c -> {
            try (final PreparedStatement ps = c.prepareStatement(sql)) {
                // The page parameters follow those of the predicate, at the index the binder reports.
                final int next = binder.bind(ps);
                ps.setInt(next, limit);
                ps.setInt(next + 1, offset);
                return SqlSession.collect(ps, SanctionStore::readView);
            }
        });
    }

    /** Advances the terms appended to a sanction that has just ended early; an unknown sanction has none. */
    private static void advanceAfter(final Connection c, final long id, final long at) throws SQLException {
        try (final PreparedStatement ps = c.prepareStatement("SELECT uuid, measure FROM bans WHERE id = ?")) {
            ps.setLong(1, id);
            final String[] owner = SqlSession.first(ps, rs -> new String[]{rs.getString(1), rs.getString(2)});
            if (owner != null) {
                advance(c, owner[0], owner[1], at);
            }
        }
    }

    /**
     * Moves the terms of one subject and measure that have not begun to run, after a term they could be waiting for ended early. Each waiting term is taken in order of its start and begins at the end of the latest term still running before it, never earlier than {@code at}; its expiry moves by the same amount, so its length is kept. A term is only ever moved earlier: one issued beside the chain later must not push a waiting term back.
     */
    private static void advance(final Connection c, final String uuid, final String measure, final long at)
            throws SQLException {
        long cursor = at;
        try (final PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(MAX(expires_at), 0) FROM bans "
                        + "WHERE uuid = ? AND measure = ? AND active = 1 AND expires_at > ? AND starts_at <= ?")) {
            ps.setString(1, uuid);
            ps.setString(2, measure);
            ps.setLong(3, at);
            ps.setLong(4, at);
            final Long running = SqlSession.first(ps, rs -> rs.getLong(1));
            cursor = Math.max(cursor, running == null ? 0L : running);
        }
        final List<long[]> waiting;
        try (final PreparedStatement ps = c.prepareStatement(
                "SELECT id, starts_at, expires_at FROM bans "
                        + "WHERE uuid = ? AND measure = ? AND lifted_at = 0 AND starts_at > ? ORDER BY starts_at ASC, id ASC")) {
            ps.setString(1, uuid);
            ps.setString(2, measure);
            ps.setLong(3, at);
            waiting = SqlSession.collect(ps, rs -> new long[]{rs.getLong(1), rs.getLong(2), rs.getLong(3)});
        }
        try (final PreparedStatement move = c.prepareStatement(
                "UPDATE bans SET starts_at = ?, expires_at = ? WHERE id = ?")) {
            for (final long[] row : waiting) {
                final long start = Math.min(row[1], cursor);
                // A zero expiry is a term that never ends: it keeps that, whenever it starts.
                final long end = row[2] == 0L ? 0L : start + (row[2] - row[1]);
                if (start != row[1]) {
                    move.setLong(1, start);
                    move.setLong(2, end);
                    move.setLong(3, row[0]);
                    move.executeUpdate();
                }
                // The next waiting term follows this one, unless this one never ends and so gives nothing to follow.
                if (end != 0L) {
                    cursor = Math.max(cursor, end);
                }
            }
        }
    }

    /** Records the state of a sanction that an amendment is about to replace. The cited provisions and the credited time are stored beside the row, so they are read here, inside the transaction of the amendment. */
    private static void snapshot(final Connection c, final long id, final String actor, final long now,
                                 final String rule, final String reason, final long expiresAt,
                                 final boolean provisional, final String measure, final long mask,
                                 final boolean active, final long startsAt) throws SQLException {
        final List<String> cited;
        try (final PreparedStatement ps = c.prepareStatement("SELECT rule FROM provisions WHERE ban_id = ?")) {
            ps.setLong(1, id);
            cited = SqlSession.collect(ps, rs -> rs.getString(1));
        }
        final Long credited;
        try (final PreparedStatement ps = c.prepareStatement("SELECT credited_ms FROM sanction_trace WHERE ban_id = ?")) {
            ps.setLong(1, id);
            credited = SqlSession.first(ps, rs -> rs.getLong(1));
        }
        Statements.insert("sanction_revision")
                .set("ban_id", id)
                .set("ts", now)
                .set("actor", actor)
                .set("rule", rule)
                .set("reason", reason)
                .set("expires_at", expiresAt)
                .set("provisions", String.join(PROVISION_SEPARATOR, cited))
                .set("provisional", provisional)
                .set("credited_ms", credited == null ? 0L : credited)
                .set("measure", measure)
                .set("behaviour_mask", mask)
                .set("active", active)
                .set("starts_at", startsAt)
                .execute(c);
    }

    /** Walks parent links up from a node to the root of its joinder chain; an unknown node is its own root. */
    private static long chainRoot(final Connection c, final long nodeId) throws SQLException {
        long root = nodeId;
        try (final PreparedStatement up = c.prepareStatement("SELECT parent_id FROM bans WHERE id = ?")) {
            while (true) {
                up.setLong(1, root);
                final long parent;
                try (final ResultSet rs = up.executeQuery()) {
                    if (!rs.next()) {
                        return root;
                    }
                    parent = rs.getLong(1);
                }
                if (parent == 0L) {
                    return root;
                }
                root = parent;
            }
        }
    }

    private static void insertProvisions(final Connection c, final long id, final List<String> rules)
            throws SQLException {
        try (final PreparedStatement ps = c.prepareStatement("INSERT INTO provisions (ban_id, rule) VALUES (?, ?)")) {
            for (final String rule : rules) {
                ps.setLong(1, id);
                ps.setString(2, rule);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** Executes an update whose sole parameter is a timestamp and returns the affected row count. */
    private static int stamped(final Connection c, final String sql, final long now) throws SQLException {
        try (final PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, now);
            return ps.executeUpdate();
        }
    }

    private static int counted(final Statement st, final String sql) throws SQLException {
        try (final ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    /** Renders the predicate of a bulk criterion; every placeholder of it binds the matched value. The mapping is closed, so criterion selection cannot inject SQL. */
    private static String bulkPredicate(final Storage.BulkCriterion criterion) {
        return switch (criterion) {
            case RULE -> "rule = ?";
            case STAFF -> "staff = ?";
            // A row recorded without an issuing sender holds an empty issuer; its attributed staff name is the closest fact it has, as in SanctionView.issuer().
            case ISSUER -> "(issued_by = ? OR (issued_by = '' AND staff = ?))";
        };
    }

    /** Binds the matched value to every placeholder of a bulk predicate, starting at an index, and returns the index after the last one. */
    private static int bindBulk(final PreparedStatement ps, final int from, final Storage.BulkCriterion criterion,
                                final String value) throws SQLException {
        final int placeholders = criterion == Storage.BulkCriterion.ISSUER ? 2 : 1;
        for (int i = 0; i < placeholders; i++) {
            ps.setString(from + i, value);
        }
        return from + placeholders;
    }

    private static Precedent readPrecedent(final ResultSet rs) throws SQLException {
        return new Precedent(rs.getInt(1), rs.getInt(2), rs.getInt(3) != 0);
    }

    private static SanctionView readView(final ResultSet rs) throws SQLException {
        return new SanctionView(
                rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getLong(6), rs.getLong(7), rs.getString(8),
                rs.getString(9), rs.getInt(10), rs.getInt(11), rs.getInt(12),
                rs.getLong(13), rs.getLong(14), rs.getString(15), rs.getInt(16),
                rs.getLong(17), rs.getInt(18), rs.getString(19), rs.getLong(20), rs.getLong(21), rs.getString(22),
                rs.getInt(23));
    }
}