package org.synergyst.minutiae.storage;

/**
 * Counts produced by one expiry sweep.
 *
 * @param expired           active sanctions deactivated on expiry
 * @param staysLapsed       stayed sanctions dropped without activation
 * @param suspensionsLapsed suspended sentences dropped without activation
 */
public record SweepResult(int expired, int staysLapsed, int suspensionsLapsed) {

    /** Reports whether the sweep altered any row. */
    public boolean mutated() {
        return expired > 0 || staysLapsed > 0 || suspensionsLapsed > 0;
    }
}