package org.synergyst.minutiae.fingerprint;

import org.bukkit.configuration.ConfigurationSection;
import org.synergyst.minutiae.log.KernelLogger;

/**
 * Immutable fingerprint subsystem configuration.
 *
 * <p>Weights are held in an array indexed by {@link SignalType#code()} for
 * constant-time lookup during capture. A weight absent from configuration falls
 * back to the type's declared default; a negative configured weight is rejected.
 *
 * <p>The assessment timeout bounds the time a connecting login waits for its
 * evasion assessment. The assessment joins storage queries on the asynchronous
 * pre-login thread, which is the accepted pattern for that event, but the join
 * is bounded so that a slow backend degrades to an unscored login rather than a
 * stalled one.
 *
 * @param enabled         master switch for capture and scoring
 * @param weights         capture weights indexed by signal type code
 * @param assessTimeoutMs upper bound on the pre-login assessment, in millis
 */
public record FingerprintConfig(boolean enabled, double[] weights, long assessTimeoutMs) {

    /**
     * Materialises configuration from a section, applying defaults for absent
     * values.
     *
     * @param section the {@code fingerprint} section, or null for all-defaults
     * @param log     diagnostic logger
     * @return an immutable configuration snapshot
     */
    public static FingerprintConfig from(final ConfigurationSection section, final KernelLogger log) {
        final boolean enabled = section == null || section.getBoolean("enabled", true);
        final long timeout = section == null ? 1_500L
                : Math.max(100L, Math.min(10_000L, section.getLong("assess-timeout-ms", 1_500L)));

        final SignalType[] types = SignalType.values();
        final double[] weights = new double[types.length];
        final ConfigurationSection weightSection =
                section == null ? null : section.getConfigurationSection("weights");

        for (final SignalType type : types) {
            final double def = type.defaultWeight();
            double value = def;
            if (weightSection != null) {
                value = weightSection.getDouble(type.configKey(), def);
            }
            if (value < 0.0d) {
                log.warn("fingerprint", "weight '%s' is negative (%.3f); using default %.3f",
                        type.configKey(), value, def);
                value = def;
            }
            weights[type.code()] = value;
        }
        return new FingerprintConfig(enabled, weights, timeout);
    }
}