package org.synergyst.minutiae.storage.sql;

import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.storage.migration.SchemaOp;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Properties;
import java.util.SequencedMap;

/**
 * Backend-specific rendering of the portions of the storage layer that are not
 * portable across SQL implementations.
 *
 * <p>The query surface of the storage layer is written once against the common
 * subset. Everything outside that subset is confined to this interface: data
 * definition, conflict resolution, case-insensitive comparison, row-count
 * bounding on deletion, connection preparation, and the transactional posture of
 * data definition. A dialect is immutable and safe for concurrent use.
 */
public interface SqlDialect {

    /** Returns the driver selector this dialect serves. */
    String name();

    /** Returns the fully qualified JDBC driver class name. */
    String driverClass();

    /** Returns the artefact coordinate that supplies the driver. */
    String driverCoordinate();

    /**
     * Builds the JDBC connection URL.
     *
     * @param config     the storage configuration
     * @param dataFolder the plugin data folder, for file-backed backends
     * @return the connection URL
     */
    String jdbcUrl(StorageConfig config, Path dataFolder);

    /**
     * Returns the connection properties, including credentials where the backend
     * requires them.
     *
     * @param config the storage configuration
     * @return the properties passed to the driver
     */
    Properties connectionProperties(StorageConfig config);

    /**
     * Applies per-connection session settings.
     *
     * @param connection a freshly opened connection
     * @param config     the storage configuration
     * @throws SQLException if a setting cannot be applied
     */
    void onConnect(Connection connection, StorageConfig config) throws SQLException;

    /**
     * Renders a table-creation statement that succeeds when the table already
     * exists.
     *
     * @param op the operation
     * @return the statement
     */
    String createTable(SchemaOp.CreateTable op);

    /**
     * Renders a column-addition statement. The runner issues it only after
     * establishing that the column is absent.
     *
     * @param op the operation
     * @return the statement
     */
    String addColumn(SchemaOp.AddColumn op);

    /**
     * Renders an index-creation statement. The runner issues it only after
     * establishing that the index is absent.
     *
     * @param op the operation
     * @return the statement
     */
    String createIndex(SchemaOp.CreateIndex op);

    /**
     * Renders an insertion that is discarded when a row with the same key
     * exists.
     *
     * @param table   table name
     * @param columns ordered columns
     * @param values  literal SQL expressions, parallel to {@code columns}
     * @return the statement
     */
    String insertIgnore(String table, List<String> columns, List<String> values);

    /**
     * Renders a conflict-resolving insertion.
     *
     * <p>Parameter placeholders are emitted for {@code columns} in order, so a
     * caller binds exactly that sequence. On conflict against {@code keyColumns}
     * the entries of {@code updates} are assigned, each value being a literal SQL
     * expression evaluated in the context of the existing row; use
     * {@link #incoming(String)} to reference the column of the row being
     * inserted.
     *
     * @param table      table name
     * @param columns    ordered inserted columns
     * @param keyColumns conflict key columns
     * @param updates    assignments applied on conflict, in emission order
     * @return the statement
     */
    String upsert(String table, List<String> columns, List<String> keyColumns,
                  SequencedMap<String, String> updates);

    /**
     * Renders a reference to a column of the row being inserted, for use in the
     * update clause of {@link #upsert}.
     *
     * @param column the column name
     * @return the expression
     */
    String incoming(String column);

    /**
     * Renders a comparison operand for case-insensitive equality.
     *
     * @param column the column name
     * @return the operand expression
     */
    String caseInsensitive(String column);

    /**
     * Renders a row-count bound for a deletion, or the empty string when the
     * backend does not support one.
     *
     * @param rows the maximum affected rows
     * @return the clause, prefixed with a space when non-empty
     */
    String deleteLimit(int rows);

    /**
     * Reports whether data definition participates in the enclosing
     * transaction. When false, the migration runner relies on per-operation
     * idempotency instead of rollback.
     *
     * @return {@code true} when data definition is transactional
     */
    boolean transactionalDdl();

    /**
     * Resolves the dialect for a driver selector.
     *
     * @param driver the selector, upper-case
     * @return the dialect
     * @throws IllegalArgumentException when the selector is unsupported
     */
    static SqlDialect of(final String driver) {
        return switch (driver) {
            case "SQLITE" -> new SqliteDialect();
            case "MYSQL" -> new MysqlDialect();
            default -> throw new IllegalArgumentException("unsupported storage driver: " + driver);
        };
    }
}