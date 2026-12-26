package org.synergyst.minutiae.storage.sql;

import org.synergyst.minutiae.storage.ArmingRow;
import org.synergyst.minutiae.storage.DirectiveRow;
import org.synergyst.minutiae.storage.Storage;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Directive area of the relational storage: the state several instances share through the backend. It holds the directive queue with its per-instance cursors, and the runtime arming decisions, which one instance records and the others adopt on reload.
 *
 * <p>Each method implements the contract of the same-named method of {@link Storage}. The store holds no mutable state and is safe for concurrent use.
 */
final class DirectiveStore {

    private final SqlSession session;
    private final String cursorUpsert;
    private final String armingUpsert;

    DirectiveStore(final SqlSession session) {
        this.session = session;
        this.cursorUpsert = session.dialect().upsert("directive_cursor", List.of("server_id", "last_id"),
                List.of("server_id"), session.replacing("last_id"));
        this.armingUpsert = session.dialect().upsert("alam_arming", List.of("automaton", "armed", "actor", "ts"),
                List.of("automaton"), session.replacing("armed", "actor", "ts"));
    }

    CompletableFuture<Long> publishDirective(final String origin, final String target, final String kind,
                                             final String subject, final String payload, final long now,
                                             final long ttlMs) {
        return session.call("directive publish", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO directives (origin, target, kind, subject, payload, created_at, expires_at) "
                            + "VALUES (?,?,?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, origin);
                ps.setString(2, target);
                ps.setString(3, kind);
                ps.setString(4, subject);
                ps.setString(5, payload);
                ps.setLong(6, now);
                ps.setLong(7, now + ttlMs);
                ps.executeUpdate();
                try (final ResultSet keys = ps.getGeneratedKeys()) {
                    return keys.next() ? keys.getLong(1) : -1L;
                }
            }
        });
    }

    CompletableFuture<List<DirectiveRow>> pollDirectives(final String serverId, final long afterId,
                                                         final long now, final int limit) {
        return session.call("directive poll", c -> {
            // A broadcast is addressed to every instance except its origin, which has already applied the effect locally; a targeted row only to its target.
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT id, origin, target, kind, subject, payload, created_at, expires_at FROM directives "
                            + "WHERE id > ? AND expires_at > ? AND ((target IS NULL AND origin <> ?) OR target = ?) "
                            + "ORDER BY id ASC LIMIT ?")) {
                ps.setLong(1, afterId);
                ps.setLong(2, now);
                ps.setString(3, serverId);
                ps.setString(4, serverId);
                ps.setInt(5, limit);
                return SqlSession.collect(ps, rs -> new DirectiveRow(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getLong(7), rs.getLong(8)));
            }
        });
    }

    CompletableFuture<Long> directiveCursor(final String serverId) {
        return session.call("directive cursor read", c -> {
            try (final PreparedStatement ps = c.prepareStatement(
                    "SELECT last_id FROM directive_cursor WHERE server_id = ?")) {
                ps.setString(1, serverId);
                final Long stored = SqlSession.first(ps, rs -> rs.getLong(1));
                // A negative cursor tells the caller that the instance has never consumed a directive, which zero could not: zero is a valid position.
                return stored == null ? -1L : stored;
            }
        });
    }

    CompletableFuture<Void> saveDirectiveCursor(final String serverId, final long lastId) {
        return session.run("directive cursor write", c -> {
            try (final PreparedStatement ps = c.prepareStatement(cursorUpsert)) {
                ps.setString(1, serverId);
                ps.setLong(2, lastId);
                ps.executeUpdate();
            }
        });
    }

    CompletableFuture<Long> maxDirectiveId() {
        return session.call("directive max-id query", c -> {
            try (final PreparedStatement ps = c.prepareStatement("SELECT COALESCE(MAX(id), 0) FROM directives")) {
                final Long max = SqlSession.first(ps, rs -> rs.getLong(1));
                return max == null ? 0L : max;
            }
        });
    }

    CompletableFuture<Integer> purgeDirectives(final long now) {
        return session.call("directive purge", c -> {
            try (final PreparedStatement ps = c.prepareStatement("DELETE FROM directives WHERE expires_at <= ?")) {
                ps.setLong(1, now);
                return ps.executeUpdate();
            }
        });
    }

    CompletableFuture<Void> saveArming(final String automaton, final boolean armed, final String actor, final long ts) {
        return session.run("arming write", c -> {
            try (final PreparedStatement ps = c.prepareStatement(armingUpsert)) {
                ps.setString(1, automaton);
                ps.setInt(2, armed ? 1 : 0);
                ps.setString(3, actor);
                ps.setLong(4, ts);
                ps.executeUpdate();
            }
        });
    }

    CompletableFuture<List<ArmingRow>> loadArming() {
        return session.call("arming load", c -> {
            try (final PreparedStatement ps = c.prepareStatement("SELECT automaton, armed, actor, ts FROM alam_arming")) {
                return SqlSession.collect(ps, rs -> new ArmingRow(
                        rs.getString(1), rs.getInt(2) != 0, rs.getString(3), rs.getLong(4)));
            }
        });
    }
}