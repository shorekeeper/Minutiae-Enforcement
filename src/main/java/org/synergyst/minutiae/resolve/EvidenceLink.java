package org.synergyst.minutiae.resolve;

import java.util.Locale;

/**
 * Validation of the two parts of an evidence reference: its location and its optional kind label.
 *
 * <p>The annotation path and the command path accept evidence through this class, so a reference admitted by one is admitted by the other. The class is stateless.
 */
public final class EvidenceLink {

    /** Longest admitted location, matching the bound of the column that stores it. */
    public static final int MAX_URL = 1024;

    /** Longest admitted kind label, matching the bound of the column that stores it. */
    public static final int MAX_TYPE = 24;

    private EvidenceLink() {
    }

    /**
     * Validates a location.
     *
     * @param raw the location as typed, possibly null
     * @return the trimmed location, or null when it is not an http or https link, exceeds the bound, or holds whitespace or a control character
     */
    public static String url(final String raw) {
        if (raw == null) {
            return null;
        }
        final String s = raw.trim();
        if (s.length() > MAX_URL) {
            return null;
        }
        // Only web links are admitted: the record is opened from chat and from the panel, and neither should hand any other scheme to a client.
        final boolean http = s.length() > 7 && s.regionMatches(true, 0, "http://", 0, 7);
        final boolean https = s.length() > 8 && s.regionMatches(true, 0, "https://", 0, 8);
        if (!http && !https) {
            return null;
        }
        for (int i = 0, n = s.length(); i < n; i++) {
            final char c = s.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                return null;
            }
        }
        return s;
    }

    /**
     * Validates a kind label.
     *
     * @param raw the label as typed, possibly null
     * @return the lowercased label, the empty string when none is given, or null when it holds anything but ASCII letters, digits, and dashes or exceeds the bound
     */
    public static String type(final String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        final String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.length() > MAX_TYPE) {
            return null;
        }
        for (int i = 0, n = s.length(); i < n; i++) {
            final char c = s.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-')) {
                return null;
            }
        }
        return s;
    }
}