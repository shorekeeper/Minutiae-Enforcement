package org.synergyst.minutiae.lang.diag;

/**
 * A single positioned compiler diagnostic.
 *
 * <p>{@code code} is a stable machine-readable identifier drawn from the code table of the language package documentation. {@code line} and {@code column} are one-based and address the first character of the offending construct; a diagnostic without a source position carries zero in both. {@code snippet} is optional display context: the source line the position falls on and, on a second line, a caret under the column. Instances are immutable value objects.
 *
 * @param severity severity class
 * @param code     stable diagnostic code
 * @param line     one-based source line, or zero
 * @param column   one-based source column, or zero
 * @param message  human-readable description; never null
 * @param snippet  the source line and a caret line joined by a newline, or null
 */
public record Diagnostic(Severity severity, String code, int line, int column, String message, String snippet) {

    private static final int WINDOW = 96;
    private static final int LEAD = 72;

    /**
     * Creates a diagnostic without a snippet.
     *
     * @param severity severity class
     * @param code     stable diagnostic code
     * @param line     one-based source line, or zero
     * @param column   one-based source column, or zero
     * @param message  human-readable description
     */
    public Diagnostic(final Severity severity, final String code, final int line, final int column,
                      final String message) {
        this(severity, code, line, column, message, null);
    }

    /**
     * Returns a copy of this diagnostic carrying a snippet.
     *
     * @param value the snippet, or null for none
     * @return the copy
     */
    public Diagnostic withSnippet(final String value) {
        return new Diagnostic(severity, code, line, column, message, value);
    }

    /** Renders the diagnostic in the canonical {@code CODE line:col message} form. */
    public String render() {
        return code + " " + line + ":" + column + ": " + message;
    }

    /**
     * Builds the snippet of a source position.
     *
     * <p>Tabs are rendered as single spaces, matching the lexer, which counts a tab as one column. A long line is cut to a bounded window around the column, so the caret offset is relative to the returned line, not to the source line.
     *
     * @param source the source text
     * @param line   the one-based line
     * @param column the one-based column
     * @return the line and the caret line joined by a newline, or null when the position lies outside the source
     */
    public static String snippetOf(final String source, final int line, final int column) {
        if (source == null || line < 1 || column < 1) {
            return null;
        }
        int start = 0;
        for (int n = 1; n < line; n++) {
            final int nl = source.indexOf('\n', start);
            if (nl < 0) {
                return null;
            }
            start = nl + 1;
        }
        int end = source.indexOf('\n', start);
        if (end < 0) {
            end = source.length();
        }
        if (end > start && source.charAt(end - 1) == '\r') {
            end--;
        }
        final String text = source.substring(start, end).replace('\t', ' ');
        final int mark = Math.min(column - 1, text.length());
        final int from = mark > LEAD ? mark - LEAD : 0;
        final int to = Math.min(text.length(), from + WINDOW);
        return text.substring(from, to) + "\n" + " ".repeat(mark - from) + "^";
    }
}