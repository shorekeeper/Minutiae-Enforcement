package org.synergyst.minutiae.storage;

/**
 * Ground on which a decision over a sanction is contested.
 *
 * <p>The constant name is the stored code of the ground.
 */
public enum AppealGround {

    /** The decision is contested on its substance: the facts, the rule, the measure, or the term. */
    MERITS,

    /** The authority behind the decision is contested, whatever its substance: a conflict of interest, an action taken against a prohibition, an action taken under another name. */
    ULTRA_VIRES;

    /**
     * Resolves a ground from its stored code.
     *
     * @param raw the stored code, possibly null
     * @return the ground; a code that names none reads as {@link #MERITS}, the ground of every case recorded without one
     */
    public static AppealGround parse(final String raw) {
        return ULTRA_VIRES.name().equals(raw) ? ULTRA_VIRES : MERITS;
    }
}