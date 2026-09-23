package org.synergyst.minutiae.storage.sql;

import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.storage.migration.ColumnType;
import org.synergyst.minutiae.storage.migration.SchemaOp;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.SequencedMap;

/**
 * SQLite dialect.
 *
 * <p>Connections are opened in write-ahead-log journal mode with
 * {@code synchronous} at NORMAL, foreign-key enforcement enabled, and a
 * per-connection busy timeout. The log permits concurrent readers alongside a
 * single writer; write serialisation is internal to the engine and bounded by
 * the busy timeout.
 *
 * <p>Unbounded text is indexable, so both text classes render identically.
 * Deletion admits no row-count bound in the default build, so a prune executes
 * as one statement per table.
 */
public final class SqliteDialect implements SqlDialect {

    @Override
    public String name() {
        return "SQLITE";
    }

    @Override
    public String driverClass() {
        return "org.sqlite.JDBC";
    }

    @Override
    public String driverCoordinate() {
        return "org.xerial:sqlite-jdbc";
    }

    @Override
    public String jdbcUrl(final StorageConfig config, final Path dataFolder) {
        final Path candidate = Path.of(config.sqliteFile());
        final Path resolved = candidate.isAbsolute() ? candidate : dataFolder.resolve(candidate);
        return "jdbc:sqlite:" + resolved.toAbsolutePath();
    }

    @Override
    public Properties connectionProperties(final StorageConfig config) {
        return new Properties();
    }

    @Override
    public void onConnect(final Connection connection, final StorageConfig config)
            throws SQLException {
        try (final Statement st = connection.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA synchronous=NORMAL");
            st.execute("PRAGMA foreign_keys=ON");
            st.execute("PRAGMA busy_timeout=" + config.busyTimeoutMs());
        }
    }

    @Override
    public String createTable(final SchemaOp.CreateTable op) {
        final StringBuilder sb = new StringBuilder(256);
        sb.append("CREATE TABLE IF NOT EXISTS ").append(op.table()).append(" (");
        boolean first = true;
        for (final SchemaOp.Column c : op.columns()) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append(column(c));
        }
        for (final String extra : op.extras()) {
            sb.append(", ").append(extra);
        }
        return sb.append(')').toString();
    }

    @Override
    public String addColumn(final SchemaOp.AddColumn op) {
        return "ALTER TABLE " + op.table() + " ADD COLUMN " + column(op.column());
    }

    @Override
    public String createIndex(final SchemaOp.CreateIndex op) {
        return "CREATE INDEX IF NOT EXISTS " + op.name() + " ON " + op.table()
                + " (" + String.join(", ", op.columns()) + ")";
    }

    @Override
    public String insertIgnore(final String table, final List<String> columns,
                               final List<String> values) {
        return "INSERT OR IGNORE INTO " + table + " (" + String.join(", ", columns)
                + ") VALUES (" + String.join(", ", values) + ")";
    }

    @Override
    public String upsert(final String table, final List<String> columns,
                         final List<String> keyColumns,
                         final SequencedMap<String, String> updates) {
        final StringBuilder sb = new StringBuilder(192);
        sb.append("INSERT INTO ").append(table).append(" (")
                .append(String.join(", ", columns)).append(") VALUES (");
        for (int i = 0; i < columns.size(); i++) {
            sb.append(i == 0 ? "?" : ", ?");
        }
        sb.append(") ON CONFLICT(").append(String.join(", ", keyColumns)).append(')');
        if (updates.isEmpty()) {
            return sb.append(" DO NOTHING").toString();
        }
        sb.append(" DO UPDATE SET ");
        boolean first = true;
        for (final Map.Entry<String, String> e : updates.entrySet()) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append(e.getKey()).append(" = ").append(e.getValue());
        }
        return sb.toString();
    }

    @Override
    public String incoming(final String column) {
        return "excluded." + column;
    }

    @Override
    public String caseInsensitive(final String column) {
        return column + " COLLATE NOCASE";
    }

    @Override
    public String deleteLimit(final int rows) {
        return "";
    }

    @Override
    public boolean transactionalDdl() {
        return true;
    }

    private static String column(final SchemaOp.Column c) {
        final StringBuilder sb = new StringBuilder(48).append(c.name()).append(' ');
        switch (c.type()) {
            case PK -> sb.append("INTEGER PRIMARY KEY AUTOINCREMENT");
            case INT -> sb.append("INTEGER");
            case REAL -> sb.append("REAL");
            case TEXT, KEY_TEXT -> sb.append("TEXT");
        }
        if (c.type() != ColumnType.PK) {
            if (c.notNull()) {
                sb.append(" NOT NULL");
            }
            if (c.defaultValue() != null) {
                sb.append(" DEFAULT ").append(c.defaultValue());
            }
        }
        return sb.toString();
    }
}