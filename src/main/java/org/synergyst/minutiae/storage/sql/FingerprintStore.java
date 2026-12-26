package org.synergyst.minutiae.storage.sql;

import org.synergyst.minutiae.fingerprint.MatchingSignalRow;
import org.synergyst.minutiae.storage.AddressRow;
import org.synergyst.minutiae.storage.BeliefRow;
import org.synergyst.minutiae.storage.ExemptionRow;
import org.synergyst.minutiae.storage.SessionIntervalRow;
import org.synergyst.minutiae.storage.SignalFreqRow;
import org.synergyst.minutiae.storage.SignalLinkRow;
import org.synergyst.minutiae.storage.SignalRow;
import org.synergyst.minutiae.storage.Storage;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Fingerprint area of the relational storage: captured signals and the queries that match and cluster them, the frequency aggregate, learned reliability beliefs, distinct-person exemptions, and the temporal trail (session intervals, activity hours, address history) that backs session correlation.
 *
 * <p>Each method implements the contract of the same-named method of {@link Storage}. The store holds no mutable state and is safe for concurrent use.
 */
final class FingerprintStore {

    private final SqlSession session;
    private final String beliefUpsert;
    private final String activityUpsert;
    private final String addressUpsert;
    private final String exemptionUpsert;

    FingerprintStore(final SqlSession session) {
        this.session = session;
        final SqlDialect dialect = session.dialect();
        this.beliefUpsert = dialect.upsert("signal_belief", List.of("type", "alpha", "beta", "updated_at"),
                List.of("type"), session.replacing("alpha", "beta", "updated_at"));
        // The two counters increment the stored row instead of taking the incoming value, which is how repeated observations accumulate.
        final LinkedHashMap<String, String> hit = new LinkedHashMap<>(2);
        hit.put("hits", "hits + 1");
        this.activityUpsert = dialect.upsert("activity_hist", List.of("uuid", "hour", "hits"),
                List.of("uuid", "hour"), hit);
        final LinkedHashMap<String, String> seen = new LinkedHashMap<>(4);
        seen.put("last_seen", dialect.incoming("last_seen"));
        seen.put("hits", "hits + 1");
        this.addressUpsert = dialect.upsert("ip_history", List.of("uuid", "ip", "first_seen", "last_seen", "hits"),
                List.of("uuid", "ip"), seen);
        this.exemptionUpsert = dialect.upsert("fingerprint_exempt", List.of("uuid_a", "uuid_b", "author", "ts"),
                List.of("uuid_a", "uuid_b"), session.replacing("author", "ts"));
    }

    // ----------------------------------------------------------------------
    // Signals
    // ----------------------------------------------------------------------

    CompletableFuture<Void> persistSignals(final long banId, final int[] types, final String[] values,
                                           final double[] weights) {
        if (types.length == 0) {
            return CompletableFuture.completedFuture(null);
        }
        return session.run("signal persist", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO signals (ban_id, type, value, weight) VALUES (?, ?, ?, ?)")) {
                for (int i = 0; i < types.length; i++) {
                    ps.setLong(1, banId);
                    ps.setInt(2, types[i]);
                    ps.setString(3, values[i]);
                    ps.setDouble(4, weights[i]);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        });
    }

    CompletableFuture<List<SignalRow>> listSignals(final long banId) {
        return session.call("signal listing", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT type, value, weight FROM signals WHERE ban_id = ? ORDER BY type")) {
                ps.setLong(1, banId);
                return SqlSession.collect(ps, rs -> new SignalRow(rs.getInt(1), rs.getString(2), rs.getDouble(3)));
            }
        });
    }

    CompletableFuture<List<MatchingSignalRow>> matchingSignals(final int[] types, final String[] values,
                                                              final long now) {
        if (types.length == 0) {
            return CompletableFuture.completedFuture(List.of());
        }
        // The inner query selects candidate accounts by at least one exact agreement; the outer query returns every stored signal of those accounts whose type is present in the probe, so the model can weigh disagreements as well as agreements. Both levels apply the same blocking predicate, each under its own alias, and each binds its own timestamp.
        final StringBuilder sql = new StringBuilder(512);
        sql.append("SELECT b.uuid, s.type, s.value, b.issued_at FROM signals s JOIN bans b ON b.id = s.ban_id WHERE ")
                .append(SanctionStore.activeBlocking("b")).append(" AND s.type IN (");
        for (int i = 0; i < types.length; i++) {
            sql.append(i == 0 ? "?" : ", ?");
        }
        sql.append(") AND b.uuid IN (SELECT b2.uuid FROM signals s2 JOIN bans b2 ON b2.id = s2.ban_id WHERE ")
                .append(SanctionStore.activeBlocking("b2")).append(" AND (");
        for (int i = 0; i < types.length; i++) {
            sql.append(i == 0 ? "" : " OR ").append("(s2.type = ? AND s2.value = ?)");
        }
        sql.append("))");
        final String statement = sql.toString();

        return session.call("matching-signal query", c -> {
            try (final PreparedStatement ps = c.prepareStatement(statement)) {
                // Parameters follow the statement text: the outer timestamp, the outer type list, the inner timestamp, then one type-value pair per probe signal.
                int idx = 1;
                ps.setLong(idx++, now);
                for (final int t : types) {
                    ps.setInt(idx++, t);
                }
                ps.setLong(idx++, now);
                for (int i = 0; i < types.length; i++) {
                    ps.setInt(idx++, types[i]);
                    ps.setString(idx++, values[i]);
                }
                return SqlSession.collect(ps, rs -> new MatchingSignalRow(
                        rs.getString(1), rs.getInt(2), rs.getString(3), rs.getLong(4)));
            }
        });
    }

    CompletableFuture<List<String>> distinctSignalValues(final int type, final int limit, final int offset) {
        return session.call("distinct signal value listing", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT DISTINCT value FROM signals WHERE type = ? ORDER BY value LIMIT ? OFFSET ?")) {
                ps.setInt(1, type);
                ps.setInt(2, limit);
                ps.setInt(3, offset);
                return SqlSession.collect(ps, rs -> rs.getString(1));
            }
        });
    }

    CompletableFuture<List<String>> accountsForSignalValue(final int type, final String value) {
        return session.call("accounts-for-signal listing", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT DISTINCT b.uuid FROM signals s JOIN bans b ON b.id = s.ban_id "
                            + "WHERE s.type = ? AND s.value = ? ORDER BY b.uuid")) {
                ps.setInt(1, type);
                ps.setString(2, value);
                return SqlSession.collect(ps, rs -> rs.getString(1));
            }
        });
    }

    CompletableFuture<List<String>> coincidentAccounts(final String uuid) {
        return session.call("coincident accounts query", c -> {
            // A self-join on type and value pairs every signal of the account with every equal signal of another account.
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT DISTINCT b2.uuid FROM signals s1 JOIN bans b1 ON b1.id = s1.ban_id "
                            + "JOIN signals s2 ON s2.type = s1.type AND s2.value = s1.value "
                            + "JOIN bans b2 ON b2.id = s2.ban_id WHERE b1.uuid = ? AND b2.uuid <> ? ORDER BY b2.uuid")) {
                ps.setString(1, uuid);
                ps.setString(2, uuid);
                return SqlSession.collect(ps, rs -> rs.getString(1));
            }
        });
    }

    CompletableFuture<List<SignalLinkRow>> listSignalLinks(final int limit) {
        return session.call("signal link listing", c -> {
            // The ordering is part of the contract: the cluster computation unions the bearers of one value by scanning contiguous runs.
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT s.type, s.value, b.uuid, s.ban_id FROM signals s JOIN bans b ON b.id = s.ban_id "
                            + "ORDER BY s.type, s.value LIMIT ?")) {
                ps.setInt(1, limit);
                return SqlSession.collect(ps, rs -> new SignalLinkRow(
                        rs.getInt(1), rs.getString(2), rs.getString(3), rs.getLong(4)));
            }
        });
    }

    // ----------------------------------------------------------------------
    // Frequency aggregate and beliefs
    // ----------------------------------------------------------------------

    CompletableFuture<Void> refreshFrequencyAggregate() {
        // The aggregate is rebuilt whole inside one transaction: a reader sees the previous aggregate or the next, never an emptied table.
        return session.transact("frequency aggregate refresh", c -> {
            try (final Statement st = c.createStatement()) {
                st.executeUpdate("DELETE FROM signal_freq");
                st.executeUpdate("INSERT INTO signal_freq (type, value, account_count) "
                        + "SELECT s.type, s.value, COUNT(DISTINCT b.uuid) FROM signals s "
                        + "JOIN bans b ON b.id = s.ban_id GROUP BY s.type, s.value");
                st.executeUpdate("UPDATE corpus_stat SET total_accounts = (SELECT COUNT(DISTINCT uuid) FROM bans) "
                        + "WHERE singleton = 0");
            }
            return null;
        });
    }

    CompletableFuture<List<SignalFreqRow>> loadFrequencies(final int limit) {
        return session.call("frequency load", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT type, value, account_count FROM signal_freq LIMIT ?")) {
                ps.setInt(1, limit);
                return SqlSession.collect(ps, rs -> new SignalFreqRow(rs.getInt(1), rs.getString(2), rs.getLong(3)));
            }
        });
    }

    CompletableFuture<Long> corpusSize() {
        return session.call("corpus size query", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT total_accounts FROM corpus_stat WHERE singleton = 0")) {
                final Long total = SqlSession.first(ps, rs -> rs.getLong(1));
                // The corpus size is a divisor of the frequency estimate, so it is never reported below one.
                return Math.max(total == null ? 0L : total, 1L);
            }
        });
    }

    CompletableFuture<List<BeliefRow>> loadBeliefs() {
        return session.call("belief load", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT type, alpha, beta, updated_at FROM signal_belief")) {
                return SqlSession.collect(ps, rs -> new BeliefRow(
                        rs.getInt(1), rs.getDouble(2), rs.getDouble(3), rs.getLong(4)));
            }
        });
    }

    CompletableFuture<Void> saveBelief(final int type, final double alpha, final double beta, final long now) {
        return session.run("belief save", c -> {
            try (final PreparedStatement ps = c.prepareStatement(beliefUpsert)) {
                ps.setInt(1, type);
                ps.setDouble(2, alpha);
                ps.setDouble(3, beta);
                ps.setLong(4, now);
                ps.executeUpdate();
            }
        });
    }

    // ----------------------------------------------------------------------
    // Distinct-person exemptions
    // ----------------------------------------------------------------------

    CompletableFuture<Void> addExemption(final String uuidA, final String uuidB, final String author, final long ts) {
        return session.run("exemption record", c -> {
            try (final PreparedStatement ps = c.prepareStatement(exemptionUpsert)) {
                ps.setString(1, uuidA);
                ps.setString(2, uuidB);
                ps.setString(3, author);
                ps.setLong(4, ts);
                ps.executeUpdate();
            }
        });
    }

    CompletableFuture<Integer> removeExemption(final String uuidA, final String uuidB) {
        return session.call("exemption removal", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM fingerprint_exempt WHERE uuid_a = ? AND uuid_b = ?")) {
                ps.setString(1, uuidA);
                ps.setString(2, uuidB);
                return ps.executeUpdate();
            }
        });
    }

    CompletableFuture<List<ExemptionRow>> loadExemptions(final int limit) {
        return session.call("exemption load", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT uuid_a, uuid_b, author, ts FROM fingerprint_exempt LIMIT ?")) {
                ps.setInt(1, limit);
                return SqlSession.collect(ps, rs -> new ExemptionRow(
                        rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4)));
            }
        });
    }

    // ----------------------------------------------------------------------
    // Temporal trail
    // ----------------------------------------------------------------------

    CompletableFuture<Long> openSessionInterval(final String uuid, final String ip, final long at) {
        return session.call("session interval open", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO session_interval (uuid, ip, login_at, logout_at) VALUES (?,?,?,0)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, uuid);
                ps.setString(2, ip);
                ps.setLong(3, at);
                ps.executeUpdate();
                try (final ResultSet keys = ps.getGeneratedKeys()) {
                    return keys.next() ? keys.getLong(1) : -1L;
                }
            }
        });
    }

    CompletableFuture<Integer> closeSessionIntervals(final String uuid, final long at) {
        return session.call("session interval close", c -> {
            // Every open interval is closed, not only the latest: one left open by a crash is closed by the account's next departure.
            try (final PreparedStatement ps = c.prepareStatement(
                    "UPDATE session_interval SET logout_at = ? WHERE uuid = ? AND logout_at = 0")) {
                ps.setLong(1, at);
                ps.setString(2, uuid);
                return ps.executeUpdate();
            }
        });
    }

    CompletableFuture<List<SessionIntervalRow>> listSessionIntervals(final String uuid, final int limit) {
        return session.call("session interval listing", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT login_at, logout_at, ip FROM session_interval WHERE uuid = ? ORDER BY login_at DESC LIMIT ?")) {
                ps.setString(1, uuid);
                ps.setInt(2, limit);
                return SqlSession.collect(ps, rs -> new SessionIntervalRow(rs.getLong(1), rs.getLong(2), rs.getString(3)));
            }
        });
    }

    CompletableFuture<Void> recordActivityHour(final String uuid, final int hour) {
        return session.run("activity hour record", c -> {
            try (final PreparedStatement ps = c.prepareStatement(activityUpsert)) {
                ps.setString(1, uuid);
                ps.setInt(2, hour);
                ps.setInt(3, 1);
                ps.executeUpdate();
            }
        });
    }

    CompletableFuture<long[]> hourHistogram(final String uuid) {
        return session.call("hour histogram query", c -> {
            final long[] hist = new long[24];
            try (final PreparedStatement ps = c.prepareStatement("SELECT hour, hits FROM activity_hist WHERE uuid = ?");
                 final ResultSet rs = bound(ps, uuid).executeQuery()) {
                while (rs.next()) {
                    final int h = rs.getInt(1);
                    // A stored hour outside the day is ignored rather than trusted as an index.
                    if (h >= 0 && h < 24) {
                        hist[h] = rs.getLong(2);
                    }
                }
            }
            return hist;
        });
    }

    CompletableFuture<Void> recordAddress(final String uuid, final String ip, final long now) {
        if (ip == null || ip.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        return session.run("address record", c -> {
            // On conflict only the last-seen time and the counter move; the first-seen time of the existing row is kept.
            try (final PreparedStatement ps = c.prepareStatement(addressUpsert)) {
                ps.setString(1, uuid);
                ps.setString(2, ip);
                ps.setLong(3, now);
                ps.setLong(4, now);
                ps.setLong(5, 1L);
                ps.executeUpdate();
            }
        });
    }

    CompletableFuture<List<AddressRow>> listAddresses(final String uuid, final int limit) {
        return session.call("address listing", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT ip, first_seen, last_seen, hits FROM ip_history WHERE uuid = ? ORDER BY last_seen DESC LIMIT ?")) {
                ps.setString(1, uuid);
                ps.setInt(2, limit);
                return SqlSession.collect(ps, rs -> new AddressRow(
                        rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)));
            }
        });
    }

    /** Binds the sole text parameter of a statement and returns the statement, for use inside a resource header. */
    private static PreparedStatement bound(final PreparedStatement ps, final String value) throws java.sql.SQLException {
        ps.setString(1, value);
        return ps;
    }
}