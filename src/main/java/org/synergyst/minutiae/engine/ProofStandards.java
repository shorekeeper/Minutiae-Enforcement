package org.synergyst.minutiae.engine;

import org.bukkit.configuration.ConfigurationSection;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.measure.Measure;

import java.util.Arrays;

/**
 * Standard of proof per measure: the posterior probability of evasion an automaton must hold before it may request the measure on an evasion event.
 *
 * <p>The standard rises with severity, so a light measure may rest on a preponderance of evidence while the heaviest requires near certainty. A measure the configuration does not list takes the standard of the nearest lighter listed measure, and a measure lighter than every listed one requires nothing.
 *
 * <p>The same scale decides when a sanction issued by hand must state its evidence: a measure whose standard reaches the {@code evidence-from} threshold is issued only with an evidence link. Without the threshold no measure demands evidence on that ground. Instances are immutable and safe for concurrent read.
 */
public final class ProofStandards {

    /** Key of the manual-evidence threshold inside the standards section; every other key names a measure. */
    private static final String EVIDENCE_KEY = "evidence-from";

    private final double[] required;
    private final double evidenceFrom;

    private ProofStandards(final double[] required, final double evidenceFrom) {
        this.required = required;
        this.evidenceFrom = evidenceFrom;
    }

    /**
     * Materialises the standards from a section. An absent section yields the defaults: WARN 0.5, MUTE 0.6, SUSPENSION 0.8, CUSTODY 0.95, and no evidence threshold. An entry naming an unknown measure, or a value outside {@code [0, 1]}, is reported and skipped.
     *
     * @param section the {@code standards} section, or null
     * @param log     diagnostic logger
     * @return the standards
     */
    public static ProofStandards from(final ConfigurationSection section, final KernelLogger log) {
        final Measure[] measures = Measure.values();
        final double[] declared = new double[measures.length];
        Arrays.fill(declared, Double.NaN);
        // Positive infinity is a threshold no standard reaches, which is how an absent threshold demands nothing.
        double evidenceFrom = Double.POSITIVE_INFINITY;
        if (section == null) {
            declared[Measure.WARN.ordinal()] = 0.5d;
            declared[Measure.MUTE.ordinal()] = 0.6d;
            declared[Measure.SUSPENSION.ordinal()] = 0.8d;
            declared[Measure.CUSTODY.ordinal()] = 0.95d;
        } else {
            for (final String key : section.getKeys(false)) {
                if (key.equals(EVIDENCE_KEY)) {
                    continue;
                }
                final Measure measure;
                try {
                    measure = Measure.parse(key);
                } catch (final IllegalArgumentException unknown) {
                    log.warn("config", "standards: unknown measure '%s'; skipped", key);
                    continue;
                }
                final double value = section.get(key) instanceof Number n ? n.doubleValue() : Double.NaN;
                if (!(value >= 0.0d && value <= 1.0d)) {
                    log.warn("config", "standards.%s must be a number in [0, 1]; skipped", key);
                    continue;
                }
                declared[measure.ordinal()] = value;
            }
            if (section.contains(EVIDENCE_KEY)) {
                final double value = section.get(EVIDENCE_KEY) instanceof Number n ? n.doubleValue() : Double.NaN;
                if (value >= 0.0d && value <= 1.0d) {
                    evidenceFrom = value;
                } else {
                    log.warn("config", "standards.%s must be a number in [0, 1]; no measure demands evidence", EVIDENCE_KEY);
                }
            }
        }
        // Measures are declared in ascending severity, so one pass carries each listed standard to the heavier unlisted measures after it.
        final double[] required = new double[measures.length];
        double carried = 0.0d;
        for (int i = 0; i < measures.length; i++) {
            if (!Double.isNaN(declared[i])) {
                carried = declared[i];
            }
            required[i] = carried;
        }
        return new ProofStandards(required, evidenceFrom);
    }

    /**
     * Returns the posterior probability a measure requires.
     *
     * @param measure the measure
     * @return the required probability in {@code [0, 1]}
     */
    public double required(final Measure measure) {
        return required[measure.ordinal()];
    }

    /**
     * Reports whether a sanction of a measure issued by hand must state its evidence.
     *
     * @param measure the measure
     * @return {@code true} when the standard of the measure reaches the configured threshold
     */
    public boolean demandsEvidence(final Measure measure) {
        return required[measure.ordinal()] >= evidenceFrom;
    }
}