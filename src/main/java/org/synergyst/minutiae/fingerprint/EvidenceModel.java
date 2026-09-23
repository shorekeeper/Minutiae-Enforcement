package org.synergyst.minutiae.fingerprint;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Calibrated probabilistic scorer for candidate identity matches.
 *
 * <p>The model implements the Fellegi-Sunter record-linkage rule over both
 * agreements and disagreements, combining the evidence of individually weak
 * signals into a single calibrated posterior probability of shared identity.
 * It is immutable after construction and safe for concurrent scoring; belief
 * updates are effected by publishing a new instance.
 *
 * <h2>Model</h2>
 *
 * <p>For each signal type {@code t} define the match and non-match likelihoods
 * of an agreement, {@code m_t = P(agree_t | M)} and {@code u_t = P(agree_t | U)}.
 * An observed agreement contributes {@code log2(m_t / u_t)} bits; an observed
 * disagreement contributes {@code log2((1 - m_t) / (1 - u_t))} bits, which is
 * negative whenever the value is rarer than the type's reliability. A type on
 * which the candidate holds no stored value contributes nothing. In base-2
 * logarithms the posterior odds are a sum:
 * <pre>
 *   S = log2 O(M) + sum over observations of weight
 *   P(M | evidence) = 1 / (1 + 2^(-S))
 * </pre>
 *
 * <h2>Hierarchical dependence gating</h2>
 *
 * <p>The independence assumption fails structurally for signal types derived
 * from one attribute: a full-address agreement entails the subnet, provider,
 * and reverse-DNS agreements, and a subnet disagreement entails a full-address
 * disagreement. Within one dependence family the model therefore admits at most
 * two facts: the most specific agreement, and the coarsest disagreement that is
 * more specific than that agreement. Every other observation of the family is
 * dominated and contributes exactly zero bits while remaining in the
 * explanation. A family with no agreement admits its coarsest disagreement
 * only, since the finer disagreements are entailed by it.
 *
 * <h2>Estimation of the non-match likelihood</h2>
 *
 * <p>The coincidental-agreement probability of a value is estimated by the
 * inverse-document-frequency estimate {@code u = n_v / N}, where {@code n_v}
 * distinct accounts bear the value out of a corpus of {@code N}, clamped to
 * {@code [1/max(N,2), 1 - eps]}. For a disagreement the stored value's
 * frequency is used.
 *
 * <h2>Reliability, decay, attenuation, bounding</h2>
 *
 * <p>The reliability {@code m_t} is the lower confidence estimate of a
 * {@link BetaBelief}. Each weight is clamped to the symmetric cap, scaled by
 * the type's temporal decay of the observation age, and, when the probe address
 * is classified as a datacenter or proxy network, every address-family weight
 * is additionally scaled by the configured attenuation in both directions: a
 * shared exit node neither confirms nor refutes shared identity.
 *
 * <h2>Complexity</h2>
 *
 * <p>Per-type logarithms, family ordinals, and ranks are precomputed at
 * construction. Scoring performs two linear passes over the observations with
 * one logarithm, one exponential, and a constant number of arithmetic
 * operations per observation, and no allocation on the numeric path beyond the
 * optional explanation list.
 */
public final class EvidenceModel {

    private static final double LN2 = 0.6931471805599453d;
    private static final double INV_LN2 = 1.0d / LN2;
    private static final double M_FLOOR = 1.0e-4;
    private static final double M_CEIL = 1.0d - 1.0e-4;

    private final double priorBits;
    private final double shrinkageZ;
    private final double weightCapBits;
    private final double flagThreshold;
    private final double datacenterAttenuation;

    private final BetaBelief[] beliefs;
    private final double[] logMEff;
    private final double[] logNotMEff;
    private final double[] lambdaPerMillis;
    private final int[] familyOrd;
    private final int[] familyRank;
    private final int familyCount;
    private final int addressFamily;
    private final int noneFamily;

    private EvidenceModel(final EvidenceConfig config, final BetaBelief[] beliefs,
                          final double[] logMEff, final double[] logNotMEff,
                          final double[] lambdaPerMillis, final int[] familyOrd,
                          final int[] familyRank) {
        final double pi = config.priorEvasionRate();
        this.priorBits = log2(pi / (1.0 - pi));
        this.shrinkageZ = config.shrinkageZ();
        this.weightCapBits = config.weightCapBits();
        this.flagThreshold = config.flagThreshold();
        this.datacenterAttenuation = config.datacenterAttenuation();
        this.beliefs = beliefs;
        this.logMEff = logMEff;
        this.logNotMEff = logNotMEff;
        this.lambdaPerMillis = lambdaPerMillis;
        this.familyOrd = familyOrd;
        this.familyRank = familyRank;
        this.familyCount = SignalType.Family.values().length;
        this.addressFamily = SignalType.Family.ADDRESS.ordinal();
        this.noneFamily = SignalType.Family.NONE.ordinal();
    }

    /**
     * Builds a model from configuration and a per-type reliability belief table.
     *
     * @param config  the evidence configuration
     * @param beliefs reliability beliefs indexed by {@link SignalType#code()};
     *                its length must equal the number of signal types
     * @return the constructed model
     * @throws IllegalArgumentException if the belief table length is wrong
     */
    public static EvidenceModel build(final EvidenceConfig config, final BetaBelief[] beliefs) {
        final SignalType[] types = SignalType.values();
        if (beliefs.length != types.length) {
            throw new IllegalArgumentException(
                    "belief table length " + beliefs.length + " != type count " + types.length);
        }
        final BetaBelief[] copy = beliefs.clone();
        final double[] logMEff = new double[types.length];
        final double[] logNotMEff = new double[types.length];
        final double[] lambda = new double[types.length];
        final int[] famOrd = new int[types.length];
        final int[] famRank = new int[types.length];
        for (int t = 0; t < types.length; t++) {
            // The conservative estimate attenuates both directions: a lower m
            // yields a smaller agreement weight and a smaller-magnitude
            // disagreement weight, so an uncertain type never dominates.
            final double mEff = clamp(copy[t].lowerConfidence(config.shrinkageZ()), M_FLOOR, M_CEIL);
            logMEff[t] = log2(mEff);
            logNotMEff[t] = log2(1.0d - mEff);
            final long half = types[t].halfLifeMillis();
            lambda[t] = half <= 0L ? 0.0d : LN2 / (double) half;
            famOrd[t] = types[t].family().ordinal();
            famRank[t] = types[t].familyRank();
        }
        return new EvidenceModel(config, copy, logMEff, logNotMEff, lambda, famOrd, famRank);
    }

    /**
     * Builds a model whose reliability beliefs are the catalogue priors.
     *
     * @param config the evidence configuration
     * @return the constructed model
     */
    public static EvidenceModel fromDefaults(final EvidenceConfig config) {
        final SignalType[] types = SignalType.values();
        final BetaBelief[] beliefs = new BetaBelief[types.length];
        for (int t = 0; t < types.length; t++) {
            beliefs[t] = types[t].reliabilityPrior();
        }
        return build(config, beliefs);
    }

    /**
     * Scores a candidate pair from its observations, supplied in
     * structure-of-arrays form.
     *
     * <p>The five arrays are parallel and describe {@code count} observations.
     * For observation {@code i}, {@code agrees[i]} reports whether the probe
     * value equals the stored value of type {@code types[i]}; {@code values[i]}
     * is the agreed value or the stored value that disagreed;
     * {@code accountCounts[i]} is the number of distinct accounts bearing that
     * value; {@code observedAt[i]} is the epoch-millisecond time of the stored
     * observation.
     *
     * @param count         number of observations described by the arrays
     * @param types         signal type codes
     * @param values        signal values
     * @param agrees        agreement flags
     * @param accountCounts per-value distinct-account counts
     * @param observedAt    per-observation timestamps in epoch milliseconds
     * @param totalAccounts corpus size {@code N}
     * @param now           scoring time in epoch milliseconds
     * @param datacenter    whether the probe address is a datacenter or proxy
     * @param explain       whether to populate the contribution list
     * @return the calibrated evidence
     */
    public MatchEvidence score(final int count, final int[] types, final String[] values,
                               final boolean[] agrees, final long[] accountCounts,
                               final long[] observedAt, final long totalAccounts,
                               final long now, final boolean datacenter, final boolean explain) {
        final double n = Math.max((double) totalAccounts, 2.0);
        final double uFloor = 1.0 / n;
        final double uCeil = 1.0 - 1.0e-9;

        // Pass one: per family, the most specific agreeing rank and, among
        // disagreements more specific than it, the coarsest rank.
        final int[] bestAgree = new int[familyCount];
        final int[] coarsestDisagree = new int[familyCount];
        Arrays.fill(bestAgree, Integer.MAX_VALUE);
        Arrays.fill(coarsestDisagree, -1);
        for (int i = 0; i < count; i++) {
            final int fam = familyOrd[types[i]];
            if (fam != noneFamily && agrees[i] && familyRank[types[i]] < bestAgree[fam]) {
                bestAgree[fam] = familyRank[types[i]];
            }
        }
        for (int i = 0; i < count; i++) {
            final int fam = familyOrd[types[i]];
            if (fam == noneFamily || agrees[i]) {
                continue;
            }
            final int rank = familyRank[types[i]];
            if (rank < bestAgree[fam] && rank > coarsestDisagree[fam]) {
                coarsestDisagree[fam] = rank;
            }
        }

        double s = priorBits;
        final List<EvidenceContribution> contribs = explain ? new ArrayList<>(count) : null;

        for (int i = 0; i < count; i++) {
            final int t = types[i];
            final int fam = familyOrd[t];
            final int rank = familyRank[t];
            final boolean admitted = fam == noneFamily
                    || (agrees[i] ? rank == bestAgree[fam] : rank == coarsestDisagree[fam]);

            final double bearers = accountCounts[i] <= 0L ? 1.0 : (double) accountCounts[i];
            final double u = clamp(bearers / n, uFloor, uCeil);

            final long age = Math.max(0L, now - observedAt[i]);
            final double lambda = lambdaPerMillis[t];
            final double decay = lambda == 0.0d ? 1.0d : Math.exp(-lambda * (double) age);

            double contribution = 0.0d;
            if (admitted) {
                double w = agrees[i]
                        ? logMEff[t] - log2(u)
                        : logNotMEff[t] - log2(1.0d - u);
                if (w > weightCapBits) {
                    w = weightCapBits;
                } else if (w < -weightCapBits) {
                    w = -weightCapBits;
                }
                final double attenuation =
                        datacenter && fam == addressFamily ? datacenterAttenuation : 1.0d;
                contribution = decay * attenuation * w;
                s += contribution;
            }
            if (contribs != null) {
                contribs.add(new EvidenceContribution(t, values[i], agrees[i],
                        contribution, u, age, decay));
            }
        }

        final double probability = 1.0 / (1.0 + Math.pow(2.0, -s));
        return new MatchEvidence(probability, s, priorBits,
                contribs == null ? List.of() : contribs, CorrelationScore.NEUTRAL);
    }

    /** Returns the prior log-odds in bits. */
    public double priorBits() {
        return priorBits;
    }

    /** Returns the posterior probability at which a candidate is flagged. */
    public double flagThreshold() {
        return flagThreshold;
    }

    /** Returns the shrinkage parameter in standard deviations. */
    public double shrinkageZ() {
        return shrinkageZ;
    }

    /**
     * Returns the reliability belief for a signal type code.
     *
     * @param type the signal type code
     * @return the belief in effect for the type
     */
    public BetaBelief beliefOf(final int type) {
        return beliefs[type];
    }

    private static double log2(final double x) {
        return Math.log(x) * INV_LN2;
    }

    private static double clamp(final double v, final double lo, final double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}