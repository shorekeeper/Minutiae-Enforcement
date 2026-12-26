package org.synergyst.minutiae.fingerprint;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

final class FrequencyKeyTest {

    @Test
    void typeAndValueDoNotRunTogether() {
        assertNotEquals(StorageFrequencyOracle.key(1, "0abc"), StorageFrequencyOracle.key(10, "abc"));
        assertEquals("1\u0000x", StorageFrequencyOracle.key(1, "x"));
    }
}