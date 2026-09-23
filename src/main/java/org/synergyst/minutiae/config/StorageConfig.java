package org.synergyst.minutiae.config;

/**
 * Immutable storage subsystem configuration.
 *
 * <p>Fields of a backend other than the selected one carry their defaults and
 * are not consulted.
 *
 * @param driver            backend selector: {@code SQLITE} or {@code MYSQL}
 * @param sqliteFile        database file path, relative to the plugin data
 *                          folder unless absolute
 * @param mysqlHost         server host
 * @param mysqlPort         server port
 * @param mysqlDatabase     schema name
 * @param mysqlUser         account name
 * @param mysqlPassword     account password
 * @param mysqlProperties   driver properties appended to the connection URL
 * @param maxConnections    upper bound on physical connections held by the pool
 * @param acquireTimeoutMs  connection borrow timeout in milliseconds
 * @param busyTimeoutMs     lock-wait bound applied per connection
 * @param validateOnBorrow  whether a borrowed connection is validated and, on
 *                          failure, reopened
 */
public record StorageConfig(String driver,
                            String sqliteFile,
                            String mysqlHost,
                            int mysqlPort,
                            String mysqlDatabase,
                            String mysqlUser,
                            String mysqlPassword,
                            String mysqlProperties,
                            int maxConnections,
                            long acquireTimeoutMs,
                            long busyTimeoutMs,
                            boolean validateOnBorrow) {

    public StorageConfig {
        if (maxConnections < 1) {
            throw new IllegalArgumentException("storage.pool.max-connections must be >= 1");
        }
        if (acquireTimeoutMs < 1) {
            throw new IllegalArgumentException("storage.pool.acquire-timeout-ms must be >= 1");
        }
        if (busyTimeoutMs < 0) {
            throw new IllegalArgumentException("storage.pool.busy-timeout-ms must be >= 0");
        }
        if (mysqlPort < 1 || mysqlPort > 65535) {
            throw new IllegalArgumentException("storage.mysql.port must lie in [1, 65535]");
        }
    }
}