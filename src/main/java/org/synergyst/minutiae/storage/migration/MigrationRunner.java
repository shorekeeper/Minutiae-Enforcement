package org.synergyst.minutiae.storage.migration;

import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.StorageException;
import org.synergyst.minutiae.storage.sql.SqlDialect;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Applies pending schema revisions.
 *
 * <p>The runner reads the applied revision from the version marker, then applies
 * every catalogued revision above it in ascending order. Column addition and
 * index creation are preceded by catalogue introspection through the driver's
 * metadata, so a revision is idempotent irrespective of the backend's support
 * for transactional data definition. On a backend where data definition is
 * transactional, each revision additionally executes within one transaction and
 * a failure rolls it back; on a backend where it is not, a failure leaves the
 * version marker unadvanced and the revision re-executes safely on the next
 * boot.
 *
 * <p>The runner is stateless and holds no connection; a connection is supplied
 * per invocation.
 */
public final class MigrationRunner {

    private final KernelLogger log;
    private final SqlDialect dialect;

    public MigrationRunner(final KernelLogger log, final SqlDialect dialect) {
        this.log = log;
        this.dialect = dialect;
    }

    /**
     * Migrates the schema to the catalogue target revision.
     *
     * @param connection an open, writable connection with autocommit enabled
     * @return the schema version after migration completes
     * @throws StorageException if any revision fails
     */
    public int migrate(final Connection connection) {
        try {
            ensureMarker(connection);
            final int current = readVersion(connection);
            final int target = MigrationCatalog.targetVersion();

            if (current >= target) {
                log.info("schema", "up to date at version %d (target %d)", current, target);
                return current;
            }

            log.info("schema", "migrating from version %d to %d on %s",
                    current, target, dialect.name());
            int applied = current;
            for (final Migration migration : MigrationCatalog.migrations()) {
                if (migration.version() <= current) {
                    continue;
                }
                applyOne(connection, migration);
                applied = migration.version();
            }
            log.info("schema", "migration complete; schema at version %d", applied);
            return applied;
        } catch (final SQLException e) {
            throw new StorageException("schema migration failed", e);
        }
    }

    private void ensureMarker(final Connection connection) throws SQLException {
        // The baseline revision is self-bootstrapping: it creates the marker
        // table it depends upon. When no marker exists the read below yields
        // zero, which selects the baseline revision for execution.
        final Migration baseline = MigrationCatalog.migrations()[0];
        try (final Statement st = connection.createStatement()) {
            for (final SchemaOp op : baseline.operations()) {
                if (op instanceof SchemaOp.CreateTable ct
                        && ct.table().equals("schema_version")) {
                    st.execute(dialect.createTable(ct));
                } else if (op instanceof SchemaOp.Seed seed
                        && seed.table().equals("schema_version")) {
                    st.execute(dialect.insertIgnore(seed.table(), seed.columns(), seed.values()));
                }
            }
        }
    }

    private int readVersion(final Connection connection) throws SQLException {
        try (final Statement st = connection.createStatement();
             final ResultSet rs = st.executeQuery(
                     "SELECT version FROM schema_version WHERE singleton = 0")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private void applyOne(final Connection connection, final Migration migration)
            throws SQLException {
        log.trace("schema", "applying v%d '%s' (%d operation(s))",
                migration.version(), migration.description(), migration.operations().size());

        final boolean transactional = dialect.transactionalDdl();
        final boolean previousAutoCommit = connection.getAutoCommit();
        if (transactional) {
            connection.setAutoCommit(false);
        }
        try {
            for (final SchemaOp op : migration.operations()) {
                apply(connection, op);
            }
            try (final Statement mark = connection.createStatement()) {
                mark.executeUpdate("UPDATE schema_version SET version = "
                        + migration.version() + " WHERE singleton = 0");
            }
            if (transactional) {
                connection.commit();
            }
            log.trace("schema", "v%d applied", migration.version());
        } catch (final SQLException e) {
            if (transactional) {
                safeRollback(connection);
            } else {
                log.error("schema", "v%d failed; the revision is idempotent and will be"
                        + " re-applied on the next boot", migration.version());
            }
            throw e;
        } finally {
            if (transactional) {
                connection.setAutoCommit(previousAutoCommit);
            }
        }
    }

    private void apply(final Connection connection, final SchemaOp op) throws SQLException {
        switch (op) {
            case SchemaOp.CreateTable ct -> exec(connection, dialect.createTable(ct));
            case SchemaOp.Seed seed -> exec(connection,
                    dialect.insertIgnore(seed.table(), seed.columns(), seed.values()));
            case SchemaOp.AddColumn ac -> {
                if (hasColumn(connection, ac.table(), ac.column().name())) {
                    log.trace("schema", "column %s.%s present; skipped",
                            ac.table(), ac.column().name());
                } else {
                    exec(connection, dialect.addColumn(ac));
                }
            }
            case SchemaOp.CreateIndex ci -> {
                if (hasIndex(connection, ci.table(), ci.name())) {
                    log.trace("schema", "index %s present; skipped", ci.name());
                } else {
                    exec(connection, dialect.createIndex(ci));
                }
            }
        }
    }

    private static void exec(final Connection connection, final String sql) throws SQLException {
        try (final Statement st = connection.createStatement()) {
            st.execute(sql);
        }
    }

    private static boolean hasColumn(final Connection connection, final String table,
                                     final String column) throws SQLException {
        final DatabaseMetaData md = connection.getMetaData();
        try (final ResultSet rs = md.getColumns(connection.getCatalog(), null, table, null)) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("COLUMN_NAME"))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasIndex(final Connection connection, final String table,
                                    final String index) throws SQLException {
        final DatabaseMetaData md = connection.getMetaData();
        final Set<String> present = new HashSet<>(8);
        try (final ResultSet rs = md.getIndexInfo(connection.getCatalog(), null, table,
                false, true)) {
            while (rs.next()) {
                final String name = rs.getString("INDEX_NAME");
                if (name != null) {
                    present.add(name.toLowerCase(Locale.ROOT));
                }
            }
        } catch (final SQLException metadataUnavailable) {
            // A driver that cannot enumerate indexes forces an unconditional
            // attempt; the statement itself then reports a genuine conflict.
            return false;
        }
        return present.contains(index.toLowerCase(Locale.ROOT));
    }

    private void safeRollback(final Connection connection) {
        try {
            connection.rollback();
        } catch (final SQLException rollbackFailure) {
            log.error("schema", rollbackFailure, "rollback failed");
        }
    }
}