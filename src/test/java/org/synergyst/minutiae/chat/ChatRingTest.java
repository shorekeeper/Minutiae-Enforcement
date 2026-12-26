package org.synergyst.minutiae.chat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

final class ChatRingTest {

    @Test
    void touchStampsActivityWithoutALine() {
        final ChatRing ring = new ChatRing(2);
        ring.record(1_000L, "a");
        ring.record(2_000L, "b");
        ring.touch(9_000L);
        assertEquals(9_000L, ring.lastActivity());
        assertEquals(2, ring.size());
        assertArrayEquals(new String[]{"a", "b"}, ring.snapshot().bodies());
    }

    @Test
    void recordOverwritesTheOldestLine() {
        final ChatRing ring = new ChatRing(2);
        ring.record(1_000L, "a");
        ring.record(2_000L, "b");
        ring.record(3_000L, "c");
        assertArrayEquals(new String[]{"b", "c"}, ring.snapshot().bodies());
    }
}