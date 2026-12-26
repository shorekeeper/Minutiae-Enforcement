package org.synergyst.minutiae.execute;

import org.bukkit.configuration.ConfigurationSection;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.time.DurationSpec;

/**
 * Immutable limits on contesting a sanction.
 *
 * <p>A sanction admits at most {@code maxPerSanction} appeals per round; the denial of the last one closes the sanction to further appeal. After a denial the next appeal is admitted only once {@code retryAfterMs} has passed, which bounds the review traffic one subject can generate.
 *
 * @param maxPerSanction appeals admitted per sanction per round, at least one
 * @param retryAfterMs   minimum distance between a denial and the next submission in milliseconds, zero for none
 */
public record AppealConfig(int maxPerSanction, long retryAfterMs) {

    private static final long DAY_MS = 86_400_000L;

    public AppealConfig {
        if (maxPerSanction < 1) {
            throw new IllegalArgumentException("appeals.max-per-sanction must be >= 1");
        }
        if (retryAfterMs < 0L) {
            throw new IllegalArgumentException("appeals.retry-after must not be negative");
        }
    }

    /** Returns the default limits: two appeals per sanction, one day between a denial and the next submission. */
    public static AppealConfig defaults() {
        return new AppealConfig(2, DAY_MS);
    }

    /**
     * Materialises the limits from a section, applying defaults for absent or invalid values.
     *
     * @param section the {@code appeals} section, or null
     * @param log     diagnostic logger
     * @return an immutable configuration snapshot
     */
    public static AppealConfig from(final ConfigurationSection section, final KernelLogger log) {
        if (section == null) {
            return defaults();
        }
        final int max = Math.max(1, section.getInt("max-per-sanction", 2));
        final String raw = String.valueOf(section.get("retry-after", "24h")).trim();
        long retry = DAY_MS;
        try {
            final DurationSpec parsed = DurationSpec.parse(raw);
            if (parsed.permanent()) {
                log.warn("config", "appeals.retry-after cannot be permanent; using 24h");
            } else {
                retry = parsed.millis();
            }
        } catch (final IllegalArgumentException e) {
            log.warn("config", "appeals.retry-after '%s' is not a duration (%s); using 24h", raw, e.getMessage());
        }
        return new AppealConfig(max, retry);
    }
}