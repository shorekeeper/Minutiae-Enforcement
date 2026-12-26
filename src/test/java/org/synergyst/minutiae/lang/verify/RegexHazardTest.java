package org.synergyst.minutiae.lang.verify;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

final class RegexHazardTest {

    @Test
    void nestedUnboundedQuantifiersAreHazardous() {
        assertNotNull(RegexHazard.check("(a+)+"));
        assertNotNull(RegexHazard.check("(a*)*"));
        assertNotNull(RegexHazard.check("x(?:y+)*z"));
        assertNotNull(RegexHazard.check("(a+){2,}"));
        assertNotNull(RegexHazard.check("((a+)b)+"));
    }

    @Test
    void repeatedIdenticalAlternativesAreHazardous() {
        assertNotNull(RegexHazard.check("(a|a)+"));
        assertNotNull(RegexHazard.check("(?:ab|c|ab)*"));
    }

    @Test
    void ordinaryPatternsPass() {
        assertNull(RegexHazard.check("a+b*"));
        assertNull(RegexHazard.check("(ab)+"));
        assertNull(RegexHazard.check("(a|b)+"));
        assertNull(RegexHazard.check("(a+)?"));
        assertNull(RegexHazard.check("(a+){2}"));
        assertNull(RegexHazard.check("(a|a)"));
    }

    @Test
    void escapesClassesAndQuotesAreSkipped() {
        assertNull(RegexHazard.check("\\(a+\\)+"));
        assertNull(RegexHazard.check("[(+]+"));
        assertNull(RegexHazard.check("\\Q(a+)+\\E"));
    }
}