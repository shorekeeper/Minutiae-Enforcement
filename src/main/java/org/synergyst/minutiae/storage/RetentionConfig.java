package org.synergyst.minutiae.storage;

import org.bukkit.configuration.ConfigurationSection;

/**
 * Immutable data-retention configuration.
 *
 * <p>Each horizon is expressed in days and bounds the age of rows retained in
 * one auxiliary table. A horizon of zero disables pruning of that table. The
 * authoritative sanction, appeal, and rule records are never pruned; only
 * derived and observational data is subject to a horizon.
 *
 * <p>{@code batchRows} bounds the rows one deletion statement affects on
 * backends that support a row-count bound, so a first prune over a large table
 * does not hold a long write lock. A backend without such a bound executes one
 * statement per table.
 *
 * @param enabled          master switch
 * @param intervalMinutes  prune period in minutes
 * @param signalDays       fingerprint signal horizon, by owning sanction age
 * @param transcriptDays   chat transcript horizon, by owning sanction age
 * @param sessionDays      session interval horizon, by login time
 * @param auditDays        audit entry horizon, by entry time
 * @param firingDays       automaton firing horizon, by firing time
 * @param addressDays      address history horizon, by last-seen time
 * @param batchRows        rows affected per deletion statement
 */
public record RetentionConfig(boolean enabled,
                              long intervalMinutes,
                              int signalDays,
                              int transcriptDays,
                              int sessionDays,
                              int auditDays,
                              int firingDays,
                              int addressDays,
                              int batchRows) {

    private static final long DAY_MS = 86_400_000L;

    /** Returns the fail-safe default configuration. */
    public static RetentionConfig defaults() {
        return new RetentionConfig(false, 360L, 365, 90, 180, 730, 90, 365, 5_000);
    }

    /**
     * Materialises configuration from a section, applying defaults for absent
     * values.
     *
     * @param section the {@code storage.retention} section, or null
     * @return an immutable configuration snapshot
     */
    public static RetentionConfig from(final ConfigurationSection section) {
        final RetentionConfig d = defaults();
        if (section == null) {
            return d;
        }
        return new RetentionConfig(
                section.getBoolean("enabled", d.enabled()),
                Math.max(1L, section.getLong("interval-minutes", d.intervalMinutes())),
                Math.max(0, section.getInt("signal-days", d.signalDays())),
                Math.max(0, section.getInt("transcript-days", d.transcriptDays())),
                Math.max(0, section.getInt("session-days", d.sessionDays())),
                Math.max(0, section.getInt("audit-days", d.auditDays())),
                Math.max(0, section.getInt("firing-days", d.firingDays())),
                Math.max(0, section.getInt("address-days", d.addressDays())),
                Math.max(100, section.getInt("batch-rows", d.batchRows())));
    }

    /**
     * Converts a day horizon to an absolute cutoff timestamp.
     *
     * @param days the horizon in days; zero disables the horizon
     * @param now  the reference time in epoch milliseconds
     * @return the cutoff, or zero when the horizon is disabled
     */
    public static long cutoff(final int days, final long now) {
        return days <= 0 ? 0L : now - days * DAY_MS;
    }
}