package org.synergyst.minutiae.lang.verify;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Syntactic scanner for pattern shapes whose backtracking cost can grow exponentially with the input.
 *
 * <p>Patterns are matched against player-controlled text on the event path, so a pattern with catastrophic backtracking is a denial-of-service vector. The scanner rejects two shapes: a group under an unbounded quantifier whose body itself contains an unbounded quantifier, as in {@code (x+)+} and {@code (x*)*}; and a group under an unbounded quantifier with two textually identical alternatives, as in {@code (x|x)+}.
 *
 * <p>The scan is conservative: it does not analyse the automaton, so a nested quantifier that is in fact unambiguous, such as {@code (a+b)+}, is rejected as well. Escapes, quoted spans, and character classes are skipped. The input is assumed to be a pattern the platform compiler accepted.
 */
public final class RegexHazard {

    /** One open group: its alternatives so far and whether its body holds an unbounded quantifier. */
    private static final class Group {

        private final List<String> alternatives = new ArrayList<>(2);
        private int alternativeStart;
        private boolean unboundedInside;

        Group(final int start) {
            this.alternativeStart = start;
        }

        void closeAlternative(final String pattern, final int end) {
            alternatives.add(pattern.substring(alternativeStart, end));
            alternativeStart = end + 1;
        }

        boolean repeatsAlternative() {
            final Set<String> seen = new HashSet<>(alternatives.size() * 2);
            for (final String alternative : alternatives) {
                if (!seen.add(alternative)) {
                    return true;
                }
            }
            return false;
        }
    }

    private RegexHazard() {
    }

    /**
     * Scans a pattern for a hazardous shape.
     *
     * @param pattern the pattern source
     * @return a short description of the first hazard found, or null when none is found
     */
    public static String check(final String pattern) {
        final Deque<Group> open = new ArrayDeque<>(4);
        // The bottom frame stands for the whole pattern; it is never closed, so an unmatched ')' cannot empty the stack.
        open.push(new Group(0));
        final int n = pattern.length();
        int i = 0;
        while (i < n) {
            final char c = pattern.charAt(i);
            if (c == '\\') {
                i = pattern.startsWith("Q", i + 1) ? quoteEnd(pattern, i + 2) : i + 2;
            } else if (c == '[') {
                i = classEnd(pattern, i) + 1;
            } else if (c == '(') {
                final int start = pattern.startsWith("?:", i + 1) ? i + 3 : i + 1;
                open.push(new Group(start));
                i = start;
            } else if (c == '|') {
                open.peek().closeAlternative(pattern, i);
                i++;
            } else if (c == ')' && open.size() > 1) {
                final Group closed = open.pop();
                closed.closeAlternative(pattern, i);
                final int after = quantifierEnd(pattern, i + 1);
                final boolean repeated = after > i + 1 && unbounded(pattern, i + 1);
                if (repeated && closed.unboundedInside) {
                    return "a nested unbounded quantifier";
                }
                if (repeated && closed.repeatsAlternative()) {
                    return "a repeated group of identical alternatives";
                }
                // An unbounded quantifier anywhere below taints every enclosing group, whichever level it sits on.
                open.peek().unboundedInside |= repeated || closed.unboundedInside;
                i = after;
            } else {
                final int after = quantifierEnd(pattern, i);
                if (after > i) {
                    open.peek().unboundedInside |= unbounded(pattern, i);
                    i = after;
                } else {
                    i++;
                }
            }
        }
        return null;
    }

    /** Returns the index past the quantifier starting at {@code i}, including a lazy or possessive suffix, or {@code i} when none starts there. */
    private static int quantifierEnd(final String p, final int i) {
        final int n = p.length();
        if (i >= n) {
            return i;
        }
        final char c = p.charAt(i);
        int end;
        if (c == '+' || c == '*' || c == '?') {
            end = i + 1;
        } else if (c == '{') {
            int j = i + 1;
            while (j < n && Character.isDigit(p.charAt(j))) {
                j++;
            }
            if (j == i + 1) {
                return i;
            }
            if (j < n && p.charAt(j) == ',') {
                j++;
                while (j < n && Character.isDigit(p.charAt(j))) {
                    j++;
                }
            }
            if (j >= n || p.charAt(j) != '}') {
                return i;
            }
            end = j + 1;
        } else {
            return i;
        }
        if (end < n && (p.charAt(end) == '?' || p.charAt(end) == '+')) {
            end++;
        }
        return end;
    }

    /** Reports whether the quantifier starting at {@code i} has no upper bound. */
    private static boolean unbounded(final String p, final int i) {
        final char c = p.charAt(i);
        if (c == '+' || c == '*') {
            return true;
        }
        return c == '{' && p.charAt(p.indexOf('}', i) - 1) == ',';
    }

    /** Returns the index of the bracket closing the character class opened at {@code i}, or the pattern length when unclosed. */
    private static int classEnd(final String p, final int i) {
        final int n = p.length();
        int j = i + 1;
        if (j < n && p.charAt(j) == '^') {
            j++;
        }
        // A closing bracket in first position is a literal member of the class.
        if (j < n && p.charAt(j) == ']') {
            j++;
        }
        while (j < n && p.charAt(j) != ']') {
            j += p.charAt(j) == '\\' ? 2 : 1;
        }
        return Math.min(j, n);
    }

    /** Returns the index past the quoted span whose body starts at {@code from}. */
    private static int quoteEnd(final String p, final int from) {
        final int end = p.indexOf("\\E", from);
        return end < 0 ? p.length() : end + 2;
    }
}