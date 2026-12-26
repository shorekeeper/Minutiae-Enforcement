package org.synergyst.minutiae.execute;

import org.bukkit.configuration.ConfigurationSection;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.time.DurationSpec;

import java.util.EnumSet;
import java.util.Set;

/**
 * Immutable policy of the second signature: which sanctions come into force only once a staff member other than the issuer has signed them.
 *
 * <p>A sanction of a listed measure needs the signature when its term never ends or reaches {@code termFromMs}; a shorter term of a listed measure does not. The signature must be given within {@code windowMs} of issuance, after which the unsigned sanction is vacated.
 *
 * @param requiredFor measures that demand a second signature
 * @param termFromMs  shortest finite term of a listed measure that demands the signature, in milliseconds; zero demands it for every term
 * @param windowMs    time allowed for the signature, in milliseconds
 */
public record CosignConfig(Set<Measure> requiredFor, long termFromMs, long windowMs) {

    private static final long DEFAULT_TERM_FROM_MS = 30L * 86_400_000L;
    private static final long DEFAULT_WINDOW_MS = 30L * 60_000L;

    public CosignConfig {
        requiredFor = Set.copyOf(requiredFor);
        if (termFromMs < 0L) {
            throw new IllegalArgumentException("cosign.term-from must not be negative");
        }
        if (windowMs < 1_000L) {
            throw new IllegalArgumentException("cosign.window must be at least one second");
        }
    }

    /**
     * Materialises the policy from a section. An absent section yields the default: the permanent measure demands the signature within 30 minutes.
     *
     * @param section the {@code cosign} section, or null
     * @param log     diagnostic logger
     * @return an immutable policy snapshot
     */
    public static CosignConfig from(final ConfigurationSection section, final KernelLogger log) {
        if (section == null) {
            return new CosignConfig(EnumSet.of(Measure.CUSTODY), DEFAULT_TERM_FROM_MS, DEFAULT_WINDOW_MS);
        }
        final EnumSet<Measure> measures = EnumSet.noneOf(Measure.class);
        for (final String name : section.getStringList("required-for")) {
            final Measure measure;
            try {
                measure = Measure.parse(name);
            } catch (final IllegalArgumentException unknown) {
                log.warn("config", "cosign.required-for: unknown measure '%s'; skipped", name);
                continue;
            }
            // An instantaneous measure is over the moment it is applied; there is no force to defer.
            if (measure.temporal() == Measure.Temporal.INSTANTANEOUS) {
                log.warn("config", "cosign.required-for: measure %s is instantaneous and cannot await a signature; skipped", measure);
                continue;
            }
            measures.add(measure);
        }
        final long termFrom = span(section, "term-from", "30d", DEFAULT_TERM_FROM_MS, 0L, log);
        final long window = span(section, "window", "30m", DEFAULT_WINDOW_MS, 1_000L, log);
        return new CosignConfig(measures, termFrom, window);
    }

    /**
     * Reports whether a sanction demands a second signature.
     *
     * @param measure the effective measure
     * @param term    the final term
     * @return {@code true} when the measure is listed and the term is open-ended or long enough
     */
    public boolean requires(final Measure measure, final DurationSpec term) {
        return requiredFor.contains(measure)
                && (measure.temporal() == Measure.Temporal.PERMANENT || term.permanent() || term.millis() >= termFromMs);
    }

    /** Reads a finite span of at least {@code floor} milliseconds, falling back with a warning on anything else. */
    private static long span(final ConfigurationSection section, final String key, final String fallbackText,
                             final long fallback, final long floor, final KernelLogger log) {
        final String raw = String.valueOf(section.get(key, fallbackText)).trim();
        try {
            final DurationSpec parsed = DurationSpec.parse(raw);
            if (!parsed.permanent() && parsed.millis() >= floor) {
                return parsed.millis();
            }
            log.warn("config", "cosign.%s '%s' is out of range; using %s", key, raw, fallbackText);
        } catch (final IllegalArgumentException e) {
            log.warn("config", "cosign.%s '%s' is not a duration (%s); using %s", key, raw, e.getMessage(), fallbackText);
        }
        return fallback;
    }
}