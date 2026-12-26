package org.synergyst.minutiae.web;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Minimal JSON support with no external dependency.
 *
 * <p>{@link #esc(String)} escapes a string for inclusion in a JSON document. {@link #parseFlat(String)} parses one flat JSON object, which is the only shape the panel's request bodies take. The parser is strict: anything that is not exactly one flat object is rejected rather than read in part, so a request is never acted on with half of its fields.
 */
public final class Json {

    private static final Pattern NUMBER = Pattern.compile("-?(?:0|[1-9]\\d*)(?:\\.\\d+)?(?:[eE][+-]?\\d+)?");

    private Json() {
    }

    /**
     * Escapes a string as a JSON string body, without surrounding quotes.
     *
     * @param s the string, or null
     * @return the escaped body
     */
    public static String esc(final String s) {
        if (s == null) {
            return "";
        }
        final StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0, n = s.length(); i < n; i++) {
            final char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    /**
     * Parses a flat JSON object into a string map.
     *
     * <p>String values are unescaped; numbers and booleans are kept in their source form. A member whose value is {@code null} is omitted from the map, so an explicit null and an absent member read the same. Nested objects and arrays, duplicate members, malformed syntax, and trailing content are rejected.
     *
     * @param body the JSON text
     * @return the members in source order
     * @throws IllegalArgumentException when the text is not exactly one flat JSON object
     */
    public static Map<String, String> parseFlat(final String body) {
        if (body == null) {
            throw new IllegalArgumentException("no body");
        }
        final Map<String, String> out = new LinkedHashMap<>();
        final Set<String> seen = new HashSet<>();
        final int n = body.length();
        int i = skip(body, 0);
        if (i >= n || body.charAt(i) != '{') {
            throw bad("expected '{'", i);
        }
        i = skip(body, i + 1);
        if (i < n && body.charAt(i) == '}') {
            i++;
        } else {
            while (true) {
                i = skip(body, i);
                final StringBuilder key = new StringBuilder(16);
                i = skip(body, string(body, i, key));
                if (i >= n || body.charAt(i) != ':') {
                    throw bad("expected ':'", i);
                }
                i = skip(body, i + 1);
                if (i >= n) {
                    throw bad("expected a value", i);
                }
                final char c = body.charAt(i);
                final String value;
                if (c == '"') {
                    final StringBuilder text = new StringBuilder(32);
                    i = string(body, i, text);
                    value = text.toString();
                } else if (c == '{' || c == '[') {
                    throw bad("nested values are not supported", i);
                } else {
                    final int start = i;
                    while (i < n && ",} \t\r\n".indexOf(body.charAt(i)) < 0) {
                        i++;
                    }
                    final String token = body.substring(start, i);
                    if (token.equals("null")) {
                        value = null;
                    } else if (token.equals("true") || token.equals("false") || NUMBER.matcher(token).matches()) {
                        value = token;
                    } else {
                        throw bad("invalid literal", start);
                    }
                }
                if (!seen.add(key.toString())) {
                    throw bad("duplicate member", i);
                }
                if (value != null) {
                    out.put(key.toString(), value);
                }
                i = skip(body, i);
                if (i < n && body.charAt(i) == ',') {
                    i++;
                    continue;
                }
                if (i < n && body.charAt(i) == '}') {
                    i++;
                    break;
                }
                throw bad("expected ',' or '}'", i);
            }
        }
        if (skip(body, i) != n) {
            throw bad("content after the object", i);
        }
        return out;
    }

    /** Reads the string literal opening at {@code i} into {@code out} and returns the index after its closing quote. */
    private static int string(final String s, final int at, final StringBuilder out) {
        final int n = s.length();
        if (at >= n || s.charAt(at) != '"') {
            throw bad("expected a string", at);
        }
        int i = at + 1;
        while (i < n) {
            final char c = s.charAt(i++);
            if (c == '"') {
                return i;
            }
            if (c < 0x20) {
                throw bad("control character in a string", i - 1);
            }
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (i >= n) {
                break;
            }
            final char e = s.charAt(i++);
            switch (e) {
                case '"', '\\', '/' -> out.append(e);
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> {
                    if (i + 4 > n) {
                        throw bad("truncated unicode escape", i);
                    }
                    try {
                        out.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                    } catch (final NumberFormatException invalid) {
                        throw bad("invalid unicode escape", i);
                    }
                    i += 4;
                }
                default -> throw bad("invalid escape", i - 1);
            }
        }
        throw bad("unterminated string", at);
    }

    private static int skip(final String s, final int from) {
        int i = from;
        while (i < s.length() && " \t\r\n".indexOf(s.charAt(i)) >= 0) {
            i++;
        }
        return i;
    }

    private static IllegalArgumentException bad(final String what, final int at) {
        return new IllegalArgumentException(what + " at offset " + at);
    }
}