package org.synergyst.minutiae.fingerprint;

/**
 * A single signal's contribution to a match score, retained for explanation.
 *
 * <p>The {@code bits} field is the decayed, capped log-likelihood-ratio weight
 * the observation added to the total. An agreement contributes a positive
 * value, or a negative one on a near-ubiquitous value; a disagreement
 * contributes a negative value. An observation dominated within its dependence
 * family contributes exactly zero and remains in the explanation.
 *
 * @param type       signal type code
 * @param value      the agreed value, or the stored value that disagreed
 * @param agrees     whether the probe value equals the stored value
 * @param bits       decayed, capped evidential weight in bits
 * @param uFrequency the estimated non-match likelihood used for the value
 * @param ageMillis  age of the stored observation at scoring time
 * @param decay      the temporal decay factor applied, in {@code [0, 1]}
 */
public record EvidenceContribution(int type,
                                   String value,
                                   boolean agrees,
                                   double bits,
                                   double uFrequency,
                                   long ageMillis,
                                   double decay) {
}