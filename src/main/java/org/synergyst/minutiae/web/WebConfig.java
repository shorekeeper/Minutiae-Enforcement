package org.synergyst.minutiae.web;

import org.bukkit.configuration.ConfigurationSection;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Immutable web-panel configuration.
 *
 * <p>The panel is disabled by default and bound to the loopback interface, a
 * fail-safe posture appropriate to a moderation control surface. Access is gated
 * by opaque tokens, each mapped to a named operator and a role: {@code read}
 * permits navigation, {@code write} additionally permits actions. A request
 * presents its token in a session cookie.
 *
 * @param enabled        whether the panel is served
 * @param bind           bind address
 * @param port           listen port
 * @param identities     token to identity
 * @param allowedOrigins permitted request origins; empty admits same-origin only
 * @param maxAttempts    failed authentications tolerated per address per window
 * @param windowMillis   attempt-counting window
 * @param lockoutMillis  refusal duration once the threshold is reached
 */
public record WebConfig(boolean enabled,
                        String bind,
                        int port,
                        Map<String, WebIdentity> identities,
                        Set<String> allowedOrigins,
                        int maxAttempts,
                        long windowMillis,
                        long lockoutMillis) {

    /**
     * Materialises configuration from a section.
     *
     * @param section the {@code web} section, or null
     * @return an immutable configuration snapshot
     */
    public static WebConfig from(final ConfigurationSection section) {
        if (section == null) {
            return new WebConfig(false, "127.0.0.1", 8787, Map.of(), Set.of(),
                    5, 300_000L, 900_000L);
        }
        final boolean enabled = section.getBoolean("enabled", false);
        final String bind = section.getString("bind", "127.0.0.1");
        final int port = section.getInt("port", 8787);

        final Map<String, WebIdentity> identities = new HashMap<>();
        for (final Object raw : section.getList("tokens", List.of())) {
            if (!(raw instanceof Map<?, ?> m)) {
                continue;
            }
            final Object token = m.get("token");
            final Object role = m.get("role");
            if (token == null || role == null) {
                continue;
            }
            // An unnamed token degrades to its role as the attribution name,
            // which is auditable but not attributable to a person; operators are
            // expected to name every token.
            final Object name = m.get("name");
            final String actor = name != null ? String.valueOf(name)
                    : "web:" + String.valueOf(role);
            identities.put(String.valueOf(token),
                    new WebIdentity(actor, String.valueOf(role)));
        }

        final Set<String> origins = new HashSet<>();
        for (final String origin : section.getStringList("allowed-origins")) {
            origins.add(origin.trim().toLowerCase(Locale.ROOT));
        }

        final ConfigurationSection login = section.getConfigurationSection("login");
        final int attempts = login == null ? 5 : login.getInt("max-attempts", 5);
        final long window = (login == null ? 300L : login.getLong("window-seconds", 300L)) * 1000L;
        final long lockout =
                (login == null ? 900L : login.getLong("lockout-seconds", 900L)) * 1000L;

        return new WebConfig(enabled, bind, port, Map.copyOf(identities), Set.copyOf(origins),
                attempts, window, lockout);
    }

    /**
     * Resolves the identity behind a token.
     *
     * <p>The comparison is performed against every configured token with a
     * length-independent, non-short-circuiting equality test, and scans all
     * entries irrespective of an early match, so that neither the comparison time
     * nor the loop duration reveals which token, if any, matched.
     *
     * @param token the token, or null
     * @return the identity, or null when the token is unknown
     */
    public WebIdentity identityOf(final String token) {
        if (token == null) {
            return null;
        }
        final byte[] presented = token.getBytes(StandardCharsets.UTF_8);
        WebIdentity match = null;
        for (final Map.Entry<String, WebIdentity> e : identities.entrySet()) {
            if (MessageDigest.isEqual(presented, e.getKey().getBytes(StandardCharsets.UTF_8))) {
                match = e.getValue();
            }
        }
        return match;
    }

    /**
     * Reports whether the deployment is bound to a loopback interface.
     *
     * @return {@code true} for a loopback bind
     */
    public boolean loopback() {
        return bind.equals("127.0.0.1") || bind.equals("::1")
                || bind.equalsIgnoreCase("localhost");
    }
}