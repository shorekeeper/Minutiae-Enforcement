package org.synergyst.minutiae.storage.sql;

import org.synergyst.minutiae.storage.AuditRow;
import org.synergyst.minutiae.storage.AutomatonStat;
import org.synergyst.minutiae.storage.ChatTranscriptRow;
import org.synergyst.minutiae.storage.EvidenceRow;
import org.synergyst.minutiae.storage.FiringRow;
import org.synergyst.minutiae.storage.PruneResult;
import org.synergyst.minutiae.storage.RetentionConfig;
import org.synergyst.minutiae.storage.SanctionTraceRow;
import org.synergyst.minutiae.storage.Storage;
import org.synergyst.minutiae.storage.StorageException;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Audit area of the relational storage: the action log, and the records that explain a sanction after the fact (case notes, chat transcripts, decision traces, automaton firings), together with the retention prune that bounds them.
 *
 * <p>Each method implements the contract of the same-named method of {@link Storage}. The store holds no mutable state and is safe for concurrent use.
 */
final class AuditStore {

    private static final String AUDIT_COLUMNS = "id, ban_id, action, actor, ts, detail";

    private final SqlSession session;
    private final String traceUpsert;

    AuditStore(final SqlSession session) {
        this.session = session;
        this.traceUpsert = session.dialect().upsert("sanction_trace",
                List.of("ban_id", "prior_sanctions", "prior_warnings", "in_probation", "escalated",
                        "ladder_index", "base_ms", "final_ms", "warn_downgrade", "departure"),
                List.of("ban_id"),
                session.replacing("prior_sanctions", "prior_warnings", "in_probation", "escalated",
                        "ladder_index", "base_ms", "final_ms", "warn_downgrade", "departure"));
    }

    /**
     * Appends an audit entry on a connection the caller owns, so the entry joins the caller's transaction and is never recorded for a change that rolled back.
     */
    static void append(final Connection c, final Long banId, final String action, final String actor,
                       final long ts, final String detail) throws SQLException {
        try (final PreparedStatement ps = c.prepareStatement(
                "INSERT INTO audit (ban_id, action, actor, ts, detail) VALUES (?, ?, ?, ?, ?)")) {
            SqlSession.setNullableLong(ps, 1, banId);
            ps.setString(2, action);
            ps.setString(3, actor);
            ps.setLong(4, ts);
            ps.setString(5, detail);
            ps.executeUpdate();
        }
    }

    // ----------------------------------------------------------------------
    // Action log and notes
    // ----------------------------------------------------------------------

    CompletableFuture<Void> recordAudit(final Long banId, final String action, final String actor,
                                        final long ts, final String detail) {
        return session.run("audit insert", c -> append(c, banId, action, actor, ts, detail));
    }

    CompletableFuture<List<AuditRow>> listAudit(final Long banId, final int limit, final int offset) {
        final String sql = "SELECT " + AUDIT_COLUMNS + " FROM audit " + (banId == null ? "" : "WHERE ban_id = ? ")
                + "ORDER BY id DESC LIMIT ? OFFSET ?";
        return session.call("audit listing", c -> {
            try (final PreparedStatement ps = c.prepareStatement(sql)) {
                int i = 1;
                // A null identifier selects the global log, whose statement carries no predicate parameter.
                if (banId != null) {
                    ps.setLong(i++, banId);
                }
                ps.setInt(i++, limit);
                ps.setInt(i, offset);
                return SqlSession.collect(ps, AuditStore::readAudit);
            }
        });
    }

    CompletableFuture<List<AuditRow>> listAuditByAction(final String action, final int limit, final int offset) {
        return session.call("audit-by-action listing", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT " + AUDIT_COLUMNS + " FROM audit WHERE action = ? ORDER BY id DESC LIMIT ? OFFSET ?")) {
                ps.setString(1, action);
                ps.setInt(2, limit);
                ps.setInt(3, offset);
                return SqlSession.collect(ps, AuditStore::readAudit);
            }
        });
    }

    CompletableFuture<Long> addCaseNote(final Long banId, final String uuid, final String author,
                                        final String text, final long ts) {
        return session.call("case note insert", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO case_notes (ban_id, uuid, author, text, ts) VALUES (?,?,?,?,?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                SqlSession.setNullableLong(ps, 1, banId);
                ps.setString(2, uuid);
                ps.setString(3, author);
                ps.setString(4, text);
                ps.setLong(5, ts);
                ps.executeUpdate();
                try (final ResultSet keys = ps.getGeneratedKeys()) {
                    return keys.next() ? keys.getLong(1) : -1L;
                }
            }
        });
    }

    // ----------------------------------------------------------------------
    // Transcripts and traces
    // ----------------------------------------------------------------------

    CompletableFuture<Void> persistTranscript(final long banId, final long[] stamps, final String[] bodies) {
        if (stamps.length == 0) {
            return CompletableFuture.completedFuture(null);
        }
        return session.run("transcript persist", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO chat_transcript (ban_id, seq, ts, message) VALUES (?, ?, ?, ?)")) {
                // The ordinal preserves the order of lines that share a millisecond, which the timestamp alone cannot.
                for (int i = 0; i < stamps.length; i++) {
                    ps.setLong(1, banId);
                    ps.setInt(2, i);
                    ps.setLong(3, stamps[i]);
                    ps.setString(4, bodies[i]);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        });
    }

    CompletableFuture<List<ChatTranscriptRow>> listTranscript(final long banId) {
        return session.call("transcript listing", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT seq, ts, message FROM chat_transcript WHERE ban_id = ? ORDER BY seq")) {
                ps.setLong(1, banId);
                return SqlSession.collect(ps, rs -> new ChatTranscriptRow(rs.getInt(1), rs.getLong(2), rs.getString(3)));
            }
        });
    }

    CompletableFuture<Void> persistTrace(final SanctionTraceRow row) {
        return session.run("trace persist", c -> {
            try (final PreparedStatement ps = c.prepareStatement(traceUpsert)) {
                ps.setLong(1, row.banId());
                ps.setInt(2, row.priorSanctions());
                ps.setInt(3, row.priorWarnings());
                ps.setInt(4, row.inProbation() ? 1 : 0);
                ps.setInt(5, row.escalated() ? 1 : 0);
                ps.setInt(6, row.ladderIndex());
                ps.setLong(7, row.baseMs());
                ps.setLong(8, row.finalMs());
                ps.setInt(9, row.warnDowngrade() ? 1 : 0);
                // The credited time is not written here: it belongs to amendments, and a trace persisted again must not reset it.
                ps.setString(10, row.departure());
                ps.executeUpdate();
            }
        });
    }

    CompletableFuture<SanctionTraceRow> findTrace(final long banId) {
        return session.call("trace lookup", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT ban_id, prior_sanctions, prior_warnings, in_probation, escalated, "
                            + "ladder_index, base_ms, final_ms, warn_downgrade, departure, credited_ms "
                            + "FROM sanction_trace WHERE ban_id = ?")) {
                ps.setLong(1, banId);
                return SqlSession.first(ps, rs -> new SanctionTraceRow(rs.getLong(1), rs.getInt(2), rs.getInt(3),
                        rs.getInt(4) != 0, rs.getInt(5) != 0, rs.getInt(6), rs.getLong(7), rs.getLong(8),
                        rs.getInt(9) != 0, rs.getString(10), rs.getLong(11)));
            }
        });
    }

    // ----------------------------------------------------------------------
    // Evidence
    // ----------------------------------------------------------------------

    CompletableFuture<Long> addEvidence(final long banId, final String url, final String type,
                                        final String addedBy, final String rank, final long ts) {
        return session.transact("evidence insert", c -> {
            // The owner is checked before the insertion, so an unknown sanction is an ordinary outcome rather than a constraint failure whose form differs per backend.
            try (final PreparedStatement ps = c.prepareStatement("SELECT id FROM bans WHERE id = ?")) {
                ps.setLong(1, banId);
                if (SqlSession.first(ps, rs -> rs.getLong(1)) == null) {
                    return -1L;
                }
            }
            final long id = Statements.insert("evidence")
                    .set("ban_id", banId)
                    .set("url", url)
                    .set("type", type == null ? "" : type)
                    .set("added_by", addedBy)
                    .set("added_rank", rank == null ? "" : rank)
                    .set("ts", ts)
                    .execute(c);
            append(c, banId, "EVIDENCE_ADD", addedBy, ts, url);
            return id;
        });
    }

    CompletableFuture<List<EvidenceRow>> listEvidence(final long banId) {
        return evidenceOf(banId, " AND removed_at = 0");
    }

    CompletableFuture<List<EvidenceRow>> listAllEvidence(final long banId) {
        return evidenceOf(banId, "");
    }

    /** Lists the evidence records of a sanction under an additional predicate, oldest first. The predicate text is a constant of the caller. */
    private CompletableFuture<List<EvidenceRow>> evidenceOf(final long banId, final String filter) {
        return session.call("evidence listing", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT id, ban_id, url, type, added_by, ts, added_rank, removed_at, removed_by FROM evidence "
                            + "WHERE ban_id = ?" + filter + " ORDER BY id")) {
                ps.setLong(1, banId);
                return SqlSession.collect(ps, rs -> {
                    final String type = rs.getString(4);
                    final String rank = rs.getString(7);
                    return new EvidenceRow(rs.getLong(1), rs.getLong(2), rs.getString(3), type == null ? "" : type,
                            rs.getString(5), rs.getLong(6), rank == null ? "" : rank, rs.getLong(8), rs.getString(9));
                });
            }
        });
    }

    CompletableFuture<Integer> removeEvidence(final long banId, final long evidenceId, final String actor,
                                              final long ts) {
        return session.transact("evidence removal", c -> {
            // The location is read first, for the audit entry. Only a record on file is found, so a second removal changes nothing.
            final String url;
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT url FROM evidence WHERE id = ? AND ban_id = ? AND removed_at = 0")) {
                ps.setLong(1, evidenceId);
                ps.setLong(2, banId);
                url = SqlSession.first(ps, rs -> rs.getString(1));
            }
            if (url == null) {
                return 0;
            }
            final int rows;
            // The record is marked, not deleted: the file of a case keeps what was withdrawn, by whom, and when. The guard on the mark lets exactly one of two concurrent removals succeed.
            try (final PreparedStatement mark = c.prepareStatement(
                    "UPDATE evidence SET removed_at = ?, removed_by = ? WHERE id = ? AND ban_id = ? AND removed_at = 0")) {
                mark.setLong(1, ts);
                mark.setString(2, actor);
                mark.setLong(3, evidenceId);
                mark.setLong(4, banId);
                rows = mark.executeUpdate();
            }
            if (rows > 0) {
                append(c, banId, "EVIDENCE_REMOVE", actor, ts, url);
            }
            return rows;
        });
    }

    CompletableFuture<Integer> restoreEvidence(final long banId, final long evidenceId, final String actor,
                                               final long ts) {
        return session.transact("evidence restoration", c -> {
            final Located found = locate(c, banId, evidenceId);
            if (found == null || found.removedAt() == 0L) {
                return 0;
            }
            final int rows;
            try (final PreparedStatement ps = c.prepareStatement(
                    "UPDATE evidence SET removed_at = 0, removed_by = NULL WHERE ban_id = ? AND id = ? AND removed_at <> 0")) {
                ps.setLong(1, banId);
                ps.setLong(2, evidenceId);
                rows = ps.executeUpdate();
            }
            if (rows > 0) {
                append(c, banId, "EVIDENCE_RESTORE", actor, ts, found.url());
            }
            return rows;
        });
    }

    CompletableFuture<Integer> purgeEvidence(final long banId, final long evidenceId, final String actor,
                                             final long ts) {
        return session.transact("evidence purge", c -> {
            final Located found = locate(c, banId, evidenceId);
            if (found == null) {
                return 0;
            }
            final int rows;
            try (final PreparedStatement drop = c.prepareStatement("DELETE FROM evidence WHERE ban_id = ? AND id = ?")) {
                drop.setLong(1, banId);
                drop.setLong(2, evidenceId);
                rows = drop.executeUpdate();
            }
            // The annotation string renders named parameters in no fixed order, so the exact text of the link is replaced inside it rather than the annotation as a whole.
            try (final PreparedStatement ps = c.prepareStatement(
                    "UPDATE bans SET annotations = REPLACE(annotations, ?, '" + REDACTED + "') WHERE id = ?")) {
                ps.setString(1, found.url());
                ps.setLong(2, banId);
                ps.executeUpdate();
            }
            // Only the entries whose whole detail is the link are rewritten; an entry that merely mentions other text is not guessed at.
            try (final PreparedStatement ps = c.prepareStatement(
                    "UPDATE audit SET detail = '" + REDACTED + "' WHERE ban_id = ? AND detail = ? "
                            + "AND action IN ('EVIDENCE_ADD', 'EVIDENCE_REMOVE', 'EVIDENCE_RESTORE')")) {
                ps.setLong(1, banId);
                ps.setString(2, found.url());
                ps.executeUpdate();
            }
            // The entry names the record by number: naming the link would keep what the purge erases.
            append(c, banId, "EVIDENCE_PURGE", actor, ts, "record #" + evidenceId);
            return rows;
        });
    }

    /** Marker written in place of a purged link. It is stored text and is not localised. */
    private static final String REDACTED = "[REDACTED]";

    /** Location and removal mark of one evidence record. */
    private record Located(String url, long removedAt) {
    }

    /** Reads one evidence record of a sanction, on file or removed; returns null when the sanction holds no such record. */
    private static Located locate(final Connection c, final long banId, final long evidenceId) throws SQLException {
        try (final PreparedStatement ps = c.prepareStatement(
                "SELECT url, removed_at FROM evidence WHERE ban_id = ? AND id = ?")) {
            ps.setLong(1, banId);
            ps.setLong(2, evidenceId);
            return SqlSession.first(ps, rs -> new Located(rs.getString(1), rs.getLong(2)));
        }
    }

    // ----------------------------------------------------------------------
    // Automaton firings
    // ----------------------------------------------------------------------

    CompletableFuture<Void> recordFiring(final FiringRow row) {
        return session.run("firing record", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO alam_firings (automaton, rule, event, subject, decision, dry_run, ban_id, ts) "
                            + "VALUES (?,?,?,?,?,?,?,?)")) {
                ps.setString(1, row.automaton());
                ps.setString(2, row.rule());
                ps.setString(3, row.event());
                ps.setString(4, row.subject());
                ps.setString(5, row.decision());
                ps.setInt(6, row.dryRun() ? 1 : 0);
                SqlSession.setNullableLong(ps, 7, row.banId());
                ps.setLong(8, row.ts());
                ps.executeUpdate();
            }
        });
    }

    CompletableFuture<List<AutomatonStat>> automatonStats(final int limit) {
        return session.call("automaton stats query", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT automaton, "
                            + "SUM(CASE WHEN decision = 'ISSUED' THEN 1 ELSE 0 END), "
                            + "SUM(CASE WHEN decision = 'DRY_RUN' THEN 1 ELSE 0 END), "
                            + "SUM(CASE WHEN decision = 'REJECTED' THEN 1 ELSE 0 END), MAX(ts) "
                            + "FROM alam_firings GROUP BY automaton ORDER BY MAX(ts) DESC LIMIT ?")) {
                ps.setInt(1, limit);
                return SqlSession.collect(ps, rs -> new AutomatonStat(rs.getString(1), rs.getInt(2),
                        rs.getInt(3), rs.getInt(4), rs.getLong(5)));
            }
        });
    }

    CompletableFuture<List<FiringRow>> listFirings(final String automaton, final int limit, final int offset) {
        return session.call("firing listing", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT automaton, rule, event, subject, decision, dry_run, ban_id, ts "
                            + "FROM alam_firings WHERE automaton = ? ORDER BY id DESC LIMIT ? OFFSET ?")) {
                ps.setString(1, automaton);
                ps.setInt(2, limit);
                ps.setInt(3, offset);
                return SqlSession.collect(ps, rs -> {
                    // The identifier is read before the null test: wasNull reports on the column read last.
                    final long banId = rs.getLong(7);
                    final Long issued = rs.wasNull() ? null : banId;
                    return new FiringRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getInt(6) != 0, issued, rs.getLong(8));
                });
            }
        });
    }

    // ----------------------------------------------------------------------
    // Retention
    // ----------------------------------------------------------------------

    CompletableFuture<PruneResult> pruneRetention(final RetentionConfig retention, final long now) {
        if (!retention.enabled()) {
            return CompletableFuture.completedFuture(PruneResult.NONE);
        }
        // Tables are pruned one after another on a single scheduler thread: the prune is background work and must not occupy several pooled connections at once.
        return session.offload(() -> {
            final int batch = retention.batchRows();
            final int signals = prune("DELETE FROM signals WHERE ban_id IN (SELECT id FROM bans WHERE issued_at < ?)",
                    RetentionConfig.cutoff(retention.signalDays(), now), batch, "signals");
            final int transcripts = prune(
                    "DELETE FROM chat_transcript WHERE ban_id IN (SELECT id FROM bans WHERE issued_at < ?)",
                    RetentionConfig.cutoff(retention.transcriptDays(), now), batch, "transcript");
            // An open interval is a connected session and is kept whatever its age.
            final int sessions = prune("DELETE FROM session_interval WHERE login_at < ? AND logout_at <> 0",
                    RetentionConfig.cutoff(retention.sessionDays(), now), batch, "session");
            final int audit = prune("DELETE FROM audit WHERE ts < ?",
                    RetentionConfig.cutoff(retention.auditDays(), now), batch, "audit");
            final int firings = prune("DELETE FROM alam_firings WHERE ts < ?",
                    RetentionConfig.cutoff(retention.firingDays(), now), batch, "firings");
            final int addresses = prune("DELETE FROM ip_history WHERE last_seen < ?",
                    RetentionConfig.cutoff(retention.addressDays(), now), batch, "address");
            return new PruneResult(signals, transcripts, sessions, audit, firings, addresses);
        });
    }

    /**
     * Executes a bounded deletion, repeating while the backend supports a row-count bound and a full batch was removed. A failure ends the deletion of this table only and is logged, so the remaining tables are still pruned.
     *
     * @param sql    the deletion, whose sole parameter is the cutoff
     * @param cutoff the cutoff timestamp; zero disables the deletion
     * @param batch  rows per statement
     * @param label  diagnostic label
     * @return the total rows removed
     */
    private int prune(final String sql, final long cutoff, final int batch, final String label) {
        if (cutoff <= 0L) {
            return 0;
        }
        final String limit = session.dialect().deleteLimit(batch);
        final String bounded = sql + limit;
        int total = 0;
        while (true) {
            final int affected;
            try {
                // Each batch borrows its own connection, so a long prune yields the pool to foreground work between statements.
                affected = session.direct("prune of " + label, c -> {
                    try (final PreparedStatement ps = c.prepareStatement(bounded)) {
                        ps.setLong(1, cutoff);
                        return ps.executeUpdate();
                    }
                });
            } catch (final StorageException e) {
                final Throwable cause = e.getCause() != null ? e.getCause() : e;
                session.log().warn("storage", "prune of %s failed: %s", label, cause.getMessage());
                return total;
            }
            total += affected;
            // Without a row-count bound the single statement removed everything; with one, a short batch means the table is drained.
            if (limit.isEmpty() || affected < batch) {
                return total;
            }
        }
    }

    private static AuditRow readAudit(final ResultSet rs) throws SQLException {
        final long banId = rs.getLong(2);
        final Long owner = rs.wasNull() ? null : banId;
        return new AuditRow(rs.getLong(1), owner, rs.getString(3), rs.getString(4), rs.getLong(5), rs.getString(6));
    }
}