package org.synergyst.minutiae.storage;

import java.util.Objects;

/**
 * What filing a claim did.
 *
 * @param appealId identifier of the case the claim concerns
 * @param outcome  effect of the filing
 */
public record FilingResult(long appealId, Outcome outcome) {

    public FilingResult {
        Objects.requireNonNull(outcome, "outcome");
    }

    /** Effect of a filing. */
    public enum Outcome {

        /** No case was pending; the claim opened one. */
        OPENED,

        /** A case was pending; the filer entered it as a further party. */
        JOINED,

        /** The filer is already a party of the pending case; nothing was written. */
        DUPLICATE
    }
}