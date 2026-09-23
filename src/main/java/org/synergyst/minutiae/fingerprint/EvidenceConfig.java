package org.synergyst.minutiae.fingerprint;

import org.bukkit.configuration.ConfigurationSection;

/**
 * Immutable configuration of the Bayesian evidence model.
 *
 * <p>The parameters govern the prior odds of evasion, the conservatism of the
 * reliability estimate, the per-signal evidential cap, the posterior
 * probability at which a login is flagged, and the attenuation applied to
 * address evidence when the connecting address belongs to a hosting or proxy
 * network.
 *
 * @param priorEvasionRate      base rate {@code pi in (0,1)} of evasion among
 *                              connections, defining the prior log-odds
 *                              {@code log2(pi / (1 - pi))}
 * @param shrinkageZ            non-negative number of standard deviations by
 *                              which each reliability estimate is shifted
 *                              downward before use
 * @param weightCapBits         symmetric bound on the evidential weight, in
 *                              bits, that a single observation may contribute
 * @param flagThreshold         posterior probability at or above which a
 *                              candidate is flagged as probable evasion
 * @param datacenterAttenuation factor in {@code [0, 1]} applied to every
 *                              address-family contribution when the probe
 *                              address is classified as a datacenter or proxy
 *                              network; a shared exit node is weak evidence in
 *                              either direction
 */
public record EvidenceConfig(double priorEvasionRate,
                             double shrinkageZ,
                             double weightCapBits,
                             double flagThreshold,
                             double datacenterAttenuation) {

    public EvidenceConfig {
        if (!(priorEvasionRate > 0.0 && priorEvasionRate < 1.0)) {
            throw new IllegalArgumentException(
                    "priorEvasionRate must lie in (0,1): " + priorEvasionRate);
        }
        if (!(shrinkageZ >= 0.0) || !Double.isFinite(shrinkageZ)) {
            throw new IllegalArgumentException(
                    "shrinkageZ must be finite and non-negative: " + shrinkageZ);
        }
        if (!(weightCapBits > 0.0) || !Double.isFinite(weightCapBits)) {
            throw new IllegalArgumentException(
                    "weightCapBits must be finite and positive: " + weightCapBits);
        }
        if (!(flagThreshold > 0.0 && flagThreshold < 1.0)) {
            throw new IllegalArgumentException(
                    "flagThreshold must lie in (0,1): " + flagThreshold);
        }
        if (!(datacenterAttenuation >= 0.0 && datacenterAttenuation <= 1.0)) {
            throw new IllegalArgumentException(
                    "datacenterAttenuation must lie in [0,1]: " + datacenterAttenuation);
        }
    }

    /** The fail-safe default configuration. */
    public static EvidenceConfig defaults() {
        return new EvidenceConfig(1.0e-3, 0.8, 12.0, 0.90, 0.3);
    }

    /**
     * Materialises configuration from a section, applying defaults for absent
     * values.
     *
     * @param section the {@code fingerprint.evidence} section, or null
     * @return an immutable configuration snapshot
     */
    public static EvidenceConfig from(final ConfigurationSection section) {
        if (section == null) {
            return defaults();
        }
        final EvidenceConfig d = defaults();
        return new EvidenceConfig(
                section.getDouble("prior-evasion-rate", d.priorEvasionRate()),
                section.getDouble("shrinkage-z", d.shrinkageZ()),
                section.getDouble("weight-cap-bits", d.weightCapBits()),
                section.getDouble("flag-threshold", d.flagThreshold()),
                section.getDouble("datacenter-attenuation", d.datacenterAttenuation()));
    }
}