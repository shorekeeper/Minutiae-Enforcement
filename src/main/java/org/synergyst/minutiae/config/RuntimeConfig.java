package org.synergyst.minutiae.config;

import org.bukkit.configuration.file.FileConfiguration;
import org.synergyst.minutiae.storage.RetentionConfig;

import java.util.Locale;

/**
 * Top-level runtime configuration snapshot.
 *
 * <p>A snapshot is materialised once from the backing {@link FileConfiguration}
 * and is thereafter immutable. Consumers hold the record directly; no live view
 * of the underlying file is exposed.
 *
 * @param storage     storage subsystem configuration
 * @param retention   data-retention configuration
 * @param rulesFile   rule registry file name
 * @param layoutsFile layout registry file name
 * @param bootVerbose whether fine-grained boot diagnostics are emitted
 */
public record RuntimeConfig(StorageConfig storage,
                            RetentionConfig retention,
                            String rulesFile,
                            String layoutsFile,
                            boolean bootVerbose) {

    /**
     * Materialises the snapshot.
     *
     * @param cfg the backing configuration
     * @return an immutable snapshot
     */
    public static RuntimeConfig from(final FileConfiguration cfg) {
        final StorageConfig storage = new StorageConfig(
                cfg.getString("storage.driver", "SQLITE").trim().toUpperCase(Locale.ROOT),
                cfg.getString("storage.sqlite.file", "minutiae.db").trim(),
                cfg.getString("storage.mysql.host", "127.0.0.1").trim(),
                cfg.getInt("storage.mysql.port", 3306),
                cfg.getString("storage.mysql.database", "minutiae").trim(),
                cfg.getString("storage.mysql.user", "minutiae").trim(),
                cfg.getString("storage.mysql.password", ""),
                cfg.getString("storage.mysql.properties", "").trim(),
                cfg.getInt("storage.pool.max-connections", 4),
                cfg.getLong("storage.pool.acquire-timeout-ms", 5000L),
                cfg.getLong("storage.pool.busy-timeout-ms", 5000L),
                cfg.getBoolean("storage.pool.validate-on-borrow", true));

        return new RuntimeConfig(storage,
                RetentionConfig.from(cfg.getConfigurationSection("storage.retention")),
                cfg.getString("rules.file", "rules.yml").trim(),
                cfg.getString("layouts.file", "layouts.yml").trim(),
                cfg.getBoolean("boot.verbose", true));
    }
}