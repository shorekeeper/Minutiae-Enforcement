package org.synergyst.minutiae.storage.sql;

import org.synergyst.minutiae.storage.AppealFiling;
import org.synergyst.minutiae.storage.AppealView;
import org.synergyst.minutiae.storage.FilingResult;
import org.synergyst.minutiae.storage.PartyRow;
import org.synergyst.minutiae.storage.Storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Appeal area of the relational storage: the filing of claims, the parties of a case, the review queue, verdicts, and the rounds that bound how often a sanction may be contested.
 *
 * <p>Each method implements the contract of the same-named method of {@link Storage}. The store holds no mutable state and is safe for concurrent use.
 */
final class AppealStore {

    /** Stored code of the contested action written by the filing path: the issuance of the sanction. */
    private static final String ACTION_ISSUANCE = "ISSUANCE";

    /** Columns of the appeal read projection, in the order {@link #read} consumes them. The last one tells whether the subject of the sanction is a party: a case that has parties and no subject among them was filed by staff alone, and a case recorded without parties was opened by the subject. */
    private static final String COLUMNS =
            "id, ban_id, appellant, text, status, verdict, reviewer, created_at, decided_at, action, ground, "
                    + "CASE WHEN EXISTS (SELECT 1 FROM case_parties p WHERE p.appeal_id = appeals.id) "
                    + "AND NOT EXISTS (SELECT 1 FROM case_parties q WHERE q.appeal_id = appeals.id AND q.role = 'SUBJECT') "
                    + "THEN 0 ELSE 1 END";

    private final SqlSession session;

    AppealStore(final SqlSession session) {
        this.session = session;
    }

    CompletableFuture<FilingResult> fileAppeal(final AppealFiling filing) {
        // The pending check and every write share one transaction, so two filings racing on one sanction cannot open two cases.
        return session.transact("appeal filing", c -> {
            final long pending = pendingOf(c, filing.banId());
            if (pending != 0L) {
                backfill(c, pending);
                if (isParty(c, pending, filing)) {
                    return new FilingResult(pending, FilingResult.Outcome.DUPLICATE);
                }
                insertParty(c, pending, filing);
                return new FilingResult(pending, FilingResult.Outcome.JOINED);
            }
            final long id = Statements.insert("appeals")
                    .set("ban_id", filing.banId())
                    .set("appellant", filing.name())
                    .set("text", filing.text())
                    .set("status", "PENDING")
                    .set("created_at", filing.now())
                    .set("action", ACTION_ISSUANCE)
                    .set("ground", filing.ground().name())
                    .execute(c);
            insertParty(c, id, filing);
            return new FilingResult(id, FilingResult.Outcome.OPENED);
        });
    }

    CompletableFuture<List<PartyRow>> listParties(final long appealId) {
        return session.call("party listing", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT appeal_id, uuid, name, role, ground, claim, text, ts FROM case_parties "
                            + "WHERE appeal_id = ? ORDER BY id ASC")) {
                ps.setLong(1, appealId);
                return SqlSession.collect(ps, rs -> new PartyRow(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getLong(8)));
            }
        });
    }

    CompletableFuture<Long> pendingAppeal(final long banId) {
        return session.call("pending appeal lookup", c -> pendingOf(c, banId));
    }

    CompletableFuture<Integer> countPendingAppeals() {
        return session.call("pending appeal count", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM appeals WHERE status = 'PENDING'")) {
                return SqlSession.scalar(ps);
            }
        });
    }

    CompletableFuture<List<AppealView>> listPendingAppeals(final int limit, final int offset) {
        return session.call("pending appeal listing", c -> {
            // Oldest first: the queue is worked in submission order.
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS + " FROM appeals WHERE status = 'PENDING' "
                            + "ORDER BY created_at ASC LIMIT ? OFFSET ?")) {
                ps.setInt(1, limit);
                ps.setInt(2, offset);
                return SqlSession.collect(ps, AppealStore::read);
            }
        });
    }

    CompletableFuture<List<AppealView>> listAppeals(final int limit, final int offset) {
        return session.call("appeal listing", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS + " FROM appeals ORDER BY id DESC LIMIT ? OFFSET ?")) {
                ps.setInt(1, limit);
                ps.setInt(2, offset);
                return SqlSession.collect(ps, AppealStore::read);
            }
        });
    }

    CompletableFuture<AppealView> findAppeal(final long id) {
        return session.call("appeal lookup", c -> {
            try (final PreparedStatement ps = c.prepareStatement("SELECT " + COLUMNS + " FROM appeals WHERE id = ?")) {
                ps.setLong(1, id);
                return SqlSession.first(ps, AppealStore::read);
            }
        });
    }

    CompletableFuture<Integer> decideAppeal(final long id, final String status, final String verdict,
                                            final String reviewer, final long now) {
        return session.transact("appeal decision", c -> {
            final int rows;
            // The guard on the pending status is the arbiter between concurrent reviewers: exactly one update affects the row.
            try (final PreparedStatement ps = c.prepareStatement(
                    "UPDATE appeals SET status = ?, verdict = ?, reviewer = ?, decided_at = ? "
                            + "WHERE id = ? AND status = 'PENDING'")) {
                ps.setString(1, status);
                ps.setString(2, verdict);
                ps.setString(3, reviewer);
                ps.setLong(4, now);
                ps.setLong(5, id);
                rows = ps.executeUpdate();
            }
            // One verdict answers every claim of the case, so the claims close with it.
            if (rows > 0) {
                try (final PreparedStatement ps = c.prepareStatement(
                        "UPDATE case_parties SET claim = 'CLOSED' WHERE appeal_id = ? AND claim = 'OPEN'")) {
                    ps.setLong(1, id);
                    ps.executeUpdate();
                }
            }
            return rows;
        });
    }

    CompletableFuture<List<AppealView>> appealRound(final long banId) {
        return session.call("appeal round listing", c -> {
            // An unknown sanction makes the subquery null, the comparison unknown, and the result empty.
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT " + COLUMNS + " FROM appeals WHERE ban_id = ? "
                            + "AND created_at >= (SELECT appeal_reopened_at FROM bans WHERE id = ?) ORDER BY id ASC")) {
                ps.setLong(1, banId);
                ps.setLong(2, banId);
                return SqlSession.collect(ps, AppealStore::read);
            }
        });
    }

    CompletableFuture<Integer> closeAppeals(final long id, final String actor, final long at, final String detail) {
        return gate("UPDATE bans SET appealable = 0 WHERE id = ? AND appealable = 1",
                false, id, "APPEAL_CLOSE", actor, at, detail);
    }

    CompletableFuture<Integer> reopenAppeals(final long id, final String actor, final long at, final String detail) {
        return gate("UPDATE bans SET appealable = 1, appeal_reopened_at = ? WHERE id = ? AND lifted_at = 0",
                true, id, "APPEAL_REOPEN", actor, at, detail);
    }

    /** Runs one appealability update and its audit entry in a single transaction. {@code stamped} tells whether the statement binds the timestamp before the identifier. */
    private CompletableFuture<Integer> gate(final String sql, final boolean stamped, final long id,
                                            final String action, final String actor, final long at,
                                            final String detail) {
        return session.transact("appealability update", c -> {
            final int rows;
            try (final PreparedStatement ps = c.prepareStatement(sql)) {
                int i = 1;
                if (stamped) {
                    ps.setLong(i++, at);
                }
                ps.setLong(i, id);
                rows = ps.executeUpdate();
            }
            // A guarded update that changed nothing leaves no audit entry: the trail records state changes, not attempts.
            if (rows > 0) {
                AuditStore.append(c, id, action, actor, at, detail);
            }
            return rows;
        });
    }

    /** Returns the identifier of the pending appeal of a sanction, or zero when there is none. */
    private static long pendingOf(final Connection c, final long banId) throws SQLException {
        try (final PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM appeals WHERE ban_id = ? AND status = 'PENDING' ORDER BY id ASC LIMIT 1")) {
            ps.setLong(1, banId);
            final Long id = SqlSession.first(ps, rs -> rs.getLong(1));
            return id == null ? 0L : id;
        }
    }

    /** Writes the subject as the party of a case recorded without parties. Such a case was opened by the subject of its sanction; without the row, a staff member entering it would make it read as a case filed by staff alone. */
    private static void backfill(final Connection c, final long appealId) throws SQLException {
        try (final PreparedStatement ps = c.prepareStatement(
                "INSERT INTO case_parties (appeal_id, uuid, name, role, ground, claim, text, ts) "
                        + "SELECT a.id, b.uuid, a.appellant, 'SUBJECT', a.ground, 'OPEN', a.text, a.created_at "
                        + "FROM appeals a JOIN bans b ON b.id = a.ban_id WHERE a.id = ? "
                        + "AND NOT EXISTS (SELECT 1 FROM case_parties p WHERE p.appeal_id = a.id)")) {
            ps.setLong(1, appealId);
            ps.executeUpdate();
        }
    }

    /** Reports whether a filer is already a party of a case: by account when the filer has one, and by name without regard to case. */
    private static boolean isParty(final Connection c, final long appealId, final AppealFiling filing)
            throws SQLException {
        try (final PreparedStatement ps = c.prepareStatement("SELECT uuid, name FROM case_parties WHERE appeal_id = ?")) {
            ps.setLong(1, appealId);
            for (final String[] row : SqlSession.collect(ps, rs -> new String[]{rs.getString(1), rs.getString(2)})) {
                if ((!filing.uuid().isEmpty() && filing.uuid().equals(row[0])) || filing.name().equalsIgnoreCase(row[1])) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void insertParty(final Connection c, final long appealId, final AppealFiling filing)
            throws SQLException {
        Statements.insert("case_parties")
                .set("appeal_id", appealId)
                .set("uuid", filing.uuid())
                .set("name", filing.name())
                .set("role", filing.role().name())
                .set("ground", filing.ground().name())
                .set("claim", "OPEN")
                .set("text", filing.text())
                .set("ts", filing.now())
                .execute(c);
    }

    private static AppealView read(final ResultSet rs) throws SQLException {
        return new AppealView(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getLong(8), rs.getLong(9),
                rs.getString(10), rs.getString(11), rs.getInt(12) != 0);
    }
}