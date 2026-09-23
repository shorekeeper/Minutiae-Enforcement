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
 * MySQL dialect, compatible with MySQL and MariaDB.
 *
 * <p>Tables are created with the InnoDB engine and a four-byte Unicode
 * character set, whose default collation is accent-insensitive and
 * case-insensitive; case-insensitive comparison therefore requires no operand
 * decoration. Unbounded text is not indexable and admits no default value, so
 * bounded text columns render as a length-limited character type.
 *
 * <p>Data definition commits implicitly, so the migration runner cannot roll a
 * failed migration back. Idempotency of every schema operation compensates: a
 * migration that fails partway is safely re-executed on the next boot, since its
 * version marker was not advanced.
 *
 * <p>The conflict clause resolves against every unique key of the table rather
 * than a named one, so the key columns supplied by the caller are not rendered.
 * Every conflict-resolving statement of the storage layer targets a table whose
 * only unique key is its primary key, so the two forms coincide.
 */
public final class MysqlDialect implements SqlDialect {

    private static final String TABLE_SUFFIX =
            " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci";

    @Override
    public String name() {
        return "MYSQL";
    }

    @Override
    public String driverClass() {
        return "com.mysql.cj.jdbc.Driver";
    }

    @Override
    public String driverCoordinate() {
        return "com.mysql:mysql-connector-j";
    }

    @Override
    public String jdbcUrl(final StorageConfig config, final Path dataFolder) {
        final StringBuilder sb = new StringBuilder(128);
        sb.append("jdbc:mysql://").append(config.mysqlHost()).append(':')
                .append(config.mysqlPort()).append('/').append(config.mysqlDatabase());
        if (!config.mysqlProperties().isEmpty()) {
            sb.append('?').append(config.mysqlProperties());
        }
        return sb.toString();
    }

    @Override
    public Properties connectionProperties(final StorageConfig config) {
        final Properties props = new Properties();
        props.setProperty("user", config.mysqlUser());
        props.setProperty("password", config.mysqlPassword());
        return props;
    }

    @Override
    public void onConnect(final Connection connection, final StorageConfig config)
            throws SQLException {
        try (final Statement st = connection.createStatement()) {
            st.execute("SET SESSION innodb_lock_wait_timeout = "
                    + Math.max(1L, config.busyTimeoutMs() / 1000L));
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
        return sb.append(')').append(TABLE_SUFFIX).toString();
    }

    @Override
    public String addColumn(final SchemaOp.AddColumn op) {
        return "ALTER TABLE " + op.table() + " ADD COLUMN " + column(op.column());
    }

    @Override
    public String createIndex(final SchemaOp.CreateIndex op) {
        return "CREATE INDEX " + op.name() + " ON " + op.table()
                + " (" + String.join(", ", op.columns()) + ")";
    }

    @Override
    public String insertIgnore(final String table, final List<String> columns,
                               final List<String> values) {
        return "INSERT IGNORE INTO " + table + " (" + String.join(", ", columns)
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
        sb.append(')');
        if (updates.isEmpty()) {
            // A no-op assignment against the first key column keeps the
            // statement well-formed while discarding the conflicting row.
            return sb.append(" ON DUPLICATE KEY UPDATE ").append(keyColumns.get(0))
                    .append(" = ").append(keyColumns.get(0)).toString();
        }
        sb.append(" ON DUPLICATE KEY UPDATE ");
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
        return "VALUES(" + column + ")";
    }

    @Override
    public String caseInsensitive(final String column) {
        return column;
    }

    @Override
    public String deleteLimit(final int rows) {
        return rows > 0 ? " LIMIT " + rows : "";
    }

    @Override
    public boolean transactionalDdl() {
        return false;
    }

    private static String column(final SchemaOp.Column c) {
        final StringBuilder sb = new StringBuilder(48).append(c.name()).append(' ');
        switch (c.type()) {
            case PK -> sb.append("BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY");
            case INT -> sb.append("BIGINT");
            case REAL -> sb.append("DOUBLE");
            case TEXT -> sb.append("TEXT");
            case KEY_TEXT -> sb.append("VARCHAR(").append(c.length()).append(')');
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