package org.synergyst.minutiae.resolve;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

final class EvidenceLinkTest {

    @Test
    void webLinksAreAdmittedAndTrimmed() {
        assertEquals("https://example.org/a?x=1&y=2", EvidenceLink.url("  https://example.org/a?x=1&y=2 "));
        assertEquals("HTTP://example.org", EvidenceLink.url("HTTP://example.org"));
    }

    @Test
    void anythingElseIsRejected() {
        assertNull(EvidenceLink.url(null));
        assertNull(EvidenceLink.url(""));
        assertNull(EvidenceLink.url("https://"));
        assertNull(EvidenceLink.url("ftp://example.org/a"));
        assertNull(EvidenceLink.url("javascript:alert(1)"));
        assertNull(EvidenceLink.url("https://example.org/a b"));
        assertNull(EvidenceLink.url("https://example.org/" + "a".repeat(EvidenceLink.MAX_URL)));
    }

    @Test
    void kindLabelIsLowercasedAndBounded() {
        assertEquals("", EvidenceLink.type(null));
        assertEquals("", EvidenceLink.type("  "));
        assertEquals("screen-shot2", EvidenceLink.type(" Screen-Shot2 "));
        assertNull(EvidenceLink.type("two words"));
        assertNull(EvidenceLink.type("видео"));
        assertNull(EvidenceLink.type("a".repeat(EvidenceLink.MAX_TYPE + 1)));
    }
}