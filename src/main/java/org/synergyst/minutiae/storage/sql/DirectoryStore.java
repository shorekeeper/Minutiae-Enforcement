package org.synergyst.minutiae.storage.sql;

import org.synergyst.minutiae.storage.RankRow;
import org.synergyst.minutiae.storage.RuleSyncResult;
import org.synergyst.minutiae.storage.Storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Directory area of the relational storage: the lookup data the other areas are displayed and validated against. It holds the denormalised rule cache, the per-staff report preferences, the account-name history, and the last rank each staff account was seen with.
 *
 * <p>Each method implements the contract of the same-named method of {@link Storage}. The store holds no mutable state and is safe for concurrent use.
 */
final class DirectoryStore {

    private final SqlSession session;
    private final String rulesUpsert;
    private final String preferenceUpsert;
    private final String usernameUpsert;
    private final String uuidByUsername;
    private final String uuidBySubjectName;
    private final String rankUpsert;

    DirectoryStore(final SqlSession session) {
        this.session = session;
        final SqlDialect dialect = session.dialect();
        this.rulesUpsert = dialect.upsert("rules_cache", List.of("rule", "description", "content_hash"),
                List.of("rule"), session.replacing("description", "content_hash"));
        this.preferenceUpsert = dialect.upsert("preferences", List.of("uuid", "verbose"),
                List.of("uuid"), session.replacing("verbose"));
        this.rankUpsert = dialect.upsert("staff_rank", List.of("uuid", "name", "rank_id", "ts"),
                List.of("uuid"), session.replacing("name", "rank_id", "ts"));
        // A repeated observation of a name refreshes its last-seen time only; the first-seen time of the existing row is kept.
        this.usernameUpsert = dialect.upsert("usernames", List.of("uuid", "name", "first_seen", "last_seen"),
                List.of("uuid", "name"), session.replacing("last_seen"));
        // Names compare without regard to case, which each backend expresses differently; the operand is rendered once here.
        this.uuidByUsername = "SELECT uuid FROM usernames WHERE " + dialect.caseInsensitive("name")
                + " = ? ORDER BY last_seen DESC LIMIT 1";
        this.uuidBySubjectName = "SELECT uuid FROM bans WHERE " + dialect.caseInsensitive("subject_name")
                + " = ? ORDER BY id DESC LIMIT 1";
    }

    // ----------------------------------------------------------------------
    // Rule cache
    // ----------------------------------------------------------------------

    CompletableFuture<RuleSyncResult> syncRuleCache(final String[] ids, final String[] descriptions,
                                                    final int[] hashes) {
        return session.transact("rule cache synchronisation", c -> {
            final Map<String, Integer> existing = new HashMap<>();
            try (final Statement st = c.createStatement();
                 final ResultSet rs = st.executeQuery("SELECT rule, content_hash FROM rules_cache")) {
                while (rs.next()) {
                    existing.put(rs.getString(1), rs.getInt(2));
                }
            }

            int added = 0;
            int changed = 0;
            int unchanged = 0;
            final Set<String> incoming = new HashSet<>(ids.length * 2);
            try (final PreparedStatement upsert = c.prepareStatement(rulesUpsert)) {
                for (int i = 0; i < ids.length; i++) {
                    incoming.add(ids[i]);
                    final Integer prior = existing.get(ids[i]);
                    if (prior == null) {
                        added++;
                    } else if (prior != hashes[i]) {
                        changed++;
                    } else {
                        // The content hash makes an unchanged rule a skipped write, so a reload of an unedited file touches no row.
                        unchanged++;
                        continue;
                    }
                    upsert.setString(1, ids[i]);
                    upsert.setString(2, descriptions[i]);
                    upsert.setInt(3, hashes[i]);
                    upsert.addBatch();
                }
                upsert.executeBatch();
            }

            int removed = 0;
            try (final PreparedStatement delete = c.prepareStatement("DELETE FROM rules_cache WHERE rule = ?")) {
                for (final String cached : existing.keySet()) {
                    if (!incoming.contains(cached)) {
                        delete.setString(1, cached);
                        delete.addBatch();
                        removed++;
                    }
                }
                delete.executeBatch();
            }
            return new RuleSyncResult(added, changed, removed, unchanged);
        });
    }

    // ----------------------------------------------------------------------
    // Preferences
    // ----------------------------------------------------------------------

    CompletableFuture<Boolean> getVerbose(final String uuid) {
        return session.call("verbose preference query", c -> {
            try (final PreparedStatement ps = c.prepareStatement("SELECT verbose FROM preferences WHERE uuid = ?")) {
                ps.setString(1, uuid);
                final Boolean stored = SqlSession.first(ps, rs -> rs.getInt(1) != 0);
                // A staff member who never chose receives verbose reports.
                return stored == null ? Boolean.TRUE : stored;
            }
        });
    }

    CompletableFuture<Void> setVerbose(final String uuid, final boolean verbose) {
        return session.run("verbose preference write", c -> {
            try (final PreparedStatement ps = c.prepareStatement(preferenceUpsert)) {
                ps.setString(1, uuid);
                ps.setInt(2, verbose ? 1 : 0);
                ps.executeUpdate();
            }
        });
    }

    // ----------------------------------------------------------------------
    // Names
    // ----------------------------------------------------------------------

    CompletableFuture<Void> recordUsername(final String uuid, final String name, final long now) {
        if (name == null || name.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        return session.run("username record", c -> {
            try (final PreparedStatement ps = c.prepareStatement(usernameUpsert)) {
                ps.setString(1, uuid);
                ps.setString(2, name);
                ps.setLong(3, now);
                ps.setLong(4, now);
                ps.executeUpdate();
            }
        });
    }

    CompletableFuture<String> resolveName(final String uuid) {
        return session.call("name resolve", c -> {
            // The username history is authoritative; the name captured on a sanction answers only for an account the server sanctioned without ever seeing it join.
            final String known = lookup(c, "SELECT name FROM usernames WHERE uuid = ? ORDER BY last_seen DESC LIMIT 1", uuid);
            return known != null ? known : lookup(c,
                    "SELECT subject_name FROM bans WHERE uuid = ? AND subject_name <> '' ORDER BY id DESC LIMIT 1", uuid);
        });
    }

    CompletableFuture<String> resolveUuidByName(final String name) {
        return session.call("uuid resolve", c -> {
            final String known = lookup(c, uuidByUsername, name);
            return known != null ? known : lookup(c, uuidBySubjectName, name);
        });
    }

    CompletableFuture<Map<String, String>> warmNames(final int limit) {
        return session.call("name warm", c -> {
            final Map<String, String> out = new HashMap<>(1024);
            // Both sources are read oldest first and the history is read second, so for every account the last write is its most recent observed name.
            fill(c, "SELECT uuid, subject_name FROM bans WHERE subject_name <> '' ORDER BY id ASC LIMIT ?", limit, out);
            fill(c, "SELECT uuid, name FROM usernames ORDER BY last_seen ASC LIMIT ?", limit, out);
            return out;
        });
    }

    CompletableFuture<Void> saveRank(final String uuid, final String name, final String rank, final long ts) {
        return session.run("rank write", c -> {
            try (final PreparedStatement ps = c.prepareStatement(rankUpsert)) {
                ps.setString(1, uuid);
                ps.setString(2, name);
                ps.setString(3, rank);
                ps.setLong(4, ts);
                ps.executeUpdate();
            }
        });
    }

    CompletableFuture<List<RankRow>> loadRanks(final int limit) {
        return session.call("rank load", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT uuid, name, rank_id, ts FROM staff_rank ORDER BY ts DESC LIMIT ?")) {
                ps.setInt(1, limit);
                return SqlSession.collect(ps, rs -> new RankRow(
                        rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4)));
            }
        });
    }

    /** Returns the first column of the first row a one-parameter query yields, or null when it yields none. */
    private static String lookup(final Connection c, final String sql, final String key) throws SQLException {
        try (final PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, key);
            return SqlSession.first(ps, rs -> rs.getString(1));
        }
    }

    private static void fill(final Connection c, final String sql, final int limit, final Map<String, String> out)
            throws SQLException {
        try (final PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setInt(1, limit);
            try (final ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getString(1), rs.getString(2));
                }
            }
        }
    }
}