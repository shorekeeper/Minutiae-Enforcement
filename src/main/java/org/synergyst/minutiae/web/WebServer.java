package org.synergyst.minutiae.web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.plugin.java.JavaPlugin;
import org.synergyst.minutiae.command.parse.CommandParseException;
import org.synergyst.minutiae.command.parse.CommandParser;
import org.synergyst.minutiae.command.parse.CommandTokenizer;
import org.synergyst.minutiae.command.parse.ParsedCommand;
import org.synergyst.minutiae.execute.AppealDecision;
import org.synergyst.minutiae.execute.LiftKind;
import org.synergyst.minutiae.execute.SanctionExecutor;
import org.synergyst.minutiae.execute.SanctionLift;
import org.synergyst.minutiae.lifecycle.LifecycleComponent;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.message.MessageKey;
import org.synergyst.minutiae.message.MessageService;
import org.synergyst.minutiae.resolve.ResolveException;
import org.synergyst.minutiae.resolve.ResolvedSanction;
import org.synergyst.minutiae.resolve.SanctionResolver;
import org.synergyst.minutiae.rule.RuleRegistry;
import org.synergyst.minutiae.storage.Storage;
import org.synergyst.minutiae.web.hive.Hive;
import org.synergyst.minutiae.web.hive.HiveChild;
import org.synergyst.minutiae.web.hive.HiveKey;
import org.synergyst.minutiae.web.hive.HivePath;
import org.synergyst.minutiae.web.hive.HiveValue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * HTTP transport for the web panel.
 *
 * <p>The server binds the configured interface and serves three surfaces: the embedded single-page application, its static assets, and its interface strings in the default locale; a read API that resolves Hive keys and performs search; and a write API that dispatches actions through the sanction lift, appeal decision, and issuance paths. Each request runs on its own virtual thread, off the server main thread, and waits for a storage stage under a fixed bound, answering 504 when the bound passes; write actions are marshalled to the main thread by the underlying engine paths.
 *
 * <h2>Sessions</h2>
 * <p>A login exchanges a configured token for a session: a random identifier held in memory with an expiry, carried by the browser in a cookie. The token itself never leaves the login request, so a leaked cookie expires and cannot be used to open further sessions. Sessions do not survive a restart. Navigation requires any session; actions require one whose identity has the {@code write} role.
 *
 * <h2>Cross-site requests</h2>
 * <p>Every request other than {@code GET} must pass three independent checks before its handler runs. Its origin must be the panel's own or an allowlisted one; an opaque origin is rejected. Its body must be declared as JSON, a content type a cross-site form cannot send. And the session cookie is issued with the strict same-site attribute. Mutating endpoints accept {@code POST} only.
 *
 * <h2>Authority</h2>
 * <p>A write action is dispatched through a synthetic sender whose permission predicate admits only the scoped {@link #WRITE_GRANTS} set. Nodes conferring moderator impersonation, aggravating commutation, and amendment are withheld, so a compromised write session cannot exceed a bounded moderation surface.
 *
 * <p>Error responses carry a machine identifier in the {@code error} field, never display text: a fixed transport identifier, or the bundle path of the message key behind a parse or resolve failure. A failure that originates in a validator without a key additionally carries the validator diagnostic in {@code detail}. Localised outcome text of an action reaches the operator through the engine, which replies to the synthetic sender.
 *
 * <p>The server holds the sole reference to the JDK {@link HttpServer} and its executor, both released on shutdown.
 */
public final class WebServer implements LifecycleComponent {

    /**
     * Permission nodes conferred on the write role. The set omits nodes that permit moderator impersonation ({@code as}), aggravating commutation, and amendment of existing sanctions, bounding the authority of a write session.
     */
    private static final Set<String> WRITE_GRANTS = Set.of(
            "minutiae.annotation.measure",
            "minutiae.annotation.count",
            "minutiae.annotation.silent",
            "minutiae.annotation.evidence",
            "minutiae.annotation.notify",
            "minutiae.annotation.warn-first",
            "minutiae.annotation.escalate",
            "minutiae.annotation.appeal",
            "minutiae.annotation.decay",
            "minutiae.annotation.ghost",
            "minutiae.annotation.rubberband",
            "minutiae.annotation.shadow",
            "minutiae.annotation.now",
            "minutiae.annotation.dry-run",
            "minutiae.annotation.link",
            "minutiae.annotation.reason",
            "minutiae.annotation.stay",
            "minutiae.annotation.commute",
            "minutiae.annotation.tariff",
            "minutiae.annotation.waive",
            "minutiae.annotation.probation",
            "minutiae.annotation.transcript",
            "minutiae.annotation.weave",
            "minutiae.annotation.depart",
            "minutiae.annotation.consecutive",
            "minutiae.waive",
            "minutiae.lift.foreign",
            "minutiae.lift.blocking",
            "minutiae.commute.mitigate");

    private static final String COOKIE = "me_session";

    /** Bundle namespace of the client interface strings; a string is served under its path without this prefix. */
    private static final String UI_PREFIX = "panel.";
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final long SESSION_TTL_MS = 12L * 60L * 60L * 1000L;
    private static final int MAX_SESSIONS = 256;

    /** Longest a request waits for one storage stage, in seconds; a slower backend yields a 504 instead of a held connection. */
    private static final long AWAIT_SECONDS = 10L;

    /** One open session: the identity it acts as and the time it stops being honoured. */
    private record Session(WebIdentity identity, long expiresAt) {
    }

    /** Stackless signal that a request cannot be accepted; carries the response status and its machine identifier. */
    private static final class Refusal extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final int status;
        private final String code;

        Refusal(final int status, final String code) {
            super(code, null, false, false);
            this.status = status;
            this.code = code;
        }
    }

    private final KernelLogger log;
    private final JavaPlugin plugin;
    private final WebConfig config;
    private final Hive hive;
    private final Storage storage;
    private final RuleRegistry rules;
    private final SanctionLift lift;
    private final SanctionResolver resolver;
    private final SanctionExecutor executor;
    private final AppealDecision appealDecision;
    private final MessageService messages;

    private final Map<String, Session> sessions = new ConcurrentHashMap<>(16);
    private final SecureRandom random = new SecureRandom();

    private HttpServer http;
    private ExecutorService pool;
    private LoginGuard loginGuard;
    private byte[] indexHtml;
    private byte[] appJs;
    private byte[] appCss;

    /**
     * Creates the transport.
     *
     * @param log            diagnostic logger
     * @param plugin         owning plugin
     * @param config         panel configuration
     * @param hive           the read projection
     * @param storage        persistence backend, for search
     * @param rules          rule registry
     * @param lift           lift path
     * @param resolver       sanction resolver
     * @param executor       sanction executor
     * @param appealDecision appeal decision path shared with the command tree
     * @param messages       localisation service rendering the client interface strings
     */
    public WebServer(final KernelLogger log,
                     final JavaPlugin plugin,
                     final WebConfig config,
                     final Hive hive,
                     final Storage storage,
                     final RuleRegistry rules,
                     final SanctionLift lift,
                     final SanctionResolver resolver,
                     final SanctionExecutor executor,
                     final AppealDecision appealDecision,
                     final MessageService messages) {
        this.log = log;
        this.plugin = plugin;
        this.config = config;
        this.hive = hive;
        this.storage = storage;
        this.rules = rules;
        this.lift = lift;
        this.resolver = resolver;
        this.executor = executor;
        this.appealDecision = appealDecision;
        this.messages = messages;
    }

    @Override
    public String tag() {
        return "web";
    }

    @Override
    public void boot() throws Exception {
        if (!config.enabled()) {
            log.info("web", "panel disabled");
            return;
        }
        indexHtml = asset("/web/index.html");
        appJs = asset("/web/app.js");
        appCss = asset("/web/app.css");

        this.loginGuard = new LoginGuard(config.maxAttempts(), config.windowMillis(), config.lockoutMillis());

        // Request handling is dominated by waits on storage stages, so each request gets a virtual thread: a slow backend parks threads instead of exhausting a fixed pool, and concurrency stays bounded by the storage connection pool.
        this.pool = Executors.newVirtualThreadPerTaskExecutor();

        this.http = HttpServer.create(new InetSocketAddress(config.bind(), config.port()), 0);
        http.setExecutor(pool);
        http.createContext("/", this::dispatch);
        http.start();

        if (!config.loopback()) {
            log.warn("web", "panel bound to a non-loopback interface without transport"
                    + " security; place it behind a reverse proxy terminating TLS");
        }
        final long unnamed = config.identities().values().stream()
                .filter(i -> i.name().startsWith("web:")).count();
        if (unnamed > 0) {
            log.warn("web", "%d token(s) carry no operator name; their actions are"
                    + " attributed to the role rather than to a person", unnamed);
        }
        log.info("web", "panel online at http://%s:%d/ (%d token(s))",
                config.bind(), config.port(), config.identities().size());
    }

    @Override
    public void shutdown() {
        if (http != null) {
            http.stop(0);
        }
        if (pool != null) {
            pool.shutdownNow();
        }
        sessions.clear();
    }

    // ----------------------------------------------------------------------
    // Dispatch
    // ----------------------------------------------------------------------

    private void dispatch(final HttpExchange ex) throws IOException {
        try {
            // Every request that can change state is checked here, before any handler: a cross-site request cannot reach the action path even with a valid session cookie.
            if (!ex.getRequestMethod().equals("GET")) {
                if (!originAllowed(ex)) {
                    throw new Refusal(403, "origin-rejected");
                }
                if (!declaresJson(ex)) {
                    throw new Refusal(415, "json-required");
                }
            }
            final String path = ex.getRequestURI().getPath();
            switch (path) {
                case "/", "/index.html" -> serve(ex, 200, "text/html; charset=utf-8", indexHtml);
                case "/app.js" -> serve(ex, 200, "application/javascript; charset=utf-8", appJs);
                case "/app.css" -> serve(ex, 200, "text/css; charset=utf-8", appCss);
                // Interface strings carry nothing a session protects and are needed by the login screen, so they are served without one.
                case "/api/strings" -> json(ex, 200, interfaceStrings());
                case "/api/login" -> handleLogin(ex);
                case "/api/session" -> handleSession(ex);
                case "/api/key" -> handleKey(ex);
                case "/api/search" -> handleSearch(ex);
                case "/api/action" -> handleAction(ex);
                default -> json(ex, 404, error("not-found"));
            }
        } catch (final Refusal refusal) {
            json(ex, refusal.status, error(refusal.code));
        } catch (final Exception e) {
            // The cause is logged and withheld from the response: an exception message may carry storage or path detail that the client has no use for.
            log.warn("web", "request failed: %s", e.getMessage());
            json(ex, 500, error("internal"));
        } finally {
            ex.close();
        }
    }

    private void handleLogin(final HttpExchange ex) throws IOException {
        requirePost(ex);
        final String client = clientAddress(ex);
        final long now = System.currentTimeMillis();
        if (loginGuard.locked(client, now)) {
            json(ex, 429, "{\"error\":\"locked-out\",\"retryAfter\":"
                    + loginGuard.remainingSeconds(client, now) + "}");
            return;
        }
        final WebIdentity identity = config.identityOf(body(ex).get("token"));
        if (identity == null) {
            if (loginGuard.fail(client, now)) {
                log.warn("web", "login lockout for %s after %d failed attempt(s)",
                        client, config.maxAttempts());
            }
            json(ex, 401, error("invalid-token"));
            return;
        }
        loginGuard.succeed(client);
        // The cookie carries the session identifier, not the token. The Secure attribute is omitted only on a loopback bind, where the absence of transport security is not exploitable.
        ex.getResponseHeaders().add("Set-Cookie",
                COOKIE + "=" + openSession(identity, now) + "; HttpOnly; SameSite=Strict; Path=/; Max-Age="
                        + SESSION_TTL_MS / 1000L + (config.loopback() ? "" : "; Secure"));
        log.info("web", "session opened for '%s' (%s) from %s",
                identity.name(), identity.role(), client);
        json(ex, 200, identityJson(identity));
    }

    private void handleSession(final HttpExchange ex) throws IOException {
        final WebIdentity identity = identityOf(ex);
        if (identity == null) {
            json(ex, 401, error("unauthenticated"));
            return;
        }
        json(ex, 200, identityJson(identity));
    }

    private void handleKey(final HttpExchange ex) throws IOException {
        if (identityOf(ex) == null) {
            json(ex, 401, error("unauthenticated"));
            return;
        }
        final String raw = query(ex).getOrDefault("path", "/");
        final HiveKey key = await(hive.resolve(HivePath.parse(raw)));
        if (key == null) {
            json(ex, 404, error("no-such-key"));
            return;
        }
        json(ex, 200, keyToJson(key));
    }

    private void handleSearch(final HttpExchange ex) throws IOException {
        if (identityOf(ex) == null) {
            json(ex, 401, error("unauthenticated"));
            return;
        }
        final String q = query(ex).getOrDefault("q", "").trim();
        final StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        if (!q.isEmpty()) {
            // The length bound keeps an all-digit query within the parsable range of a signed 64-bit integer, so the numeric branch cannot throw.
            if (q.length() <= 18 && q.chars().allMatch(Character::isDigit)) {
                final var v = await(storage.findVisibleSanction(Long.parseLong(q)));
                if (v != null) {
                    final String path = "/HKEY_CASES/Players/" + v.uuid()
                            + "/Sanctions/" + v.measure() + "/" + v.staff() + "/" + v.id();
                    first = result(sb, first, path, "#" + v.id() + " " + v.measure(), "sanction");
                }
            } else {
                final String byName = await(storage.resolveUuidByName(q));
                if (byName != null) {
                    first = result(sb, first, "/HKEY_CASES/Players/" + byName, q, "subject");
                } else {
                    final var op = plugin.getServer().getOfflinePlayerIfCached(q);
                    if (op != null) {
                        first = result(sb, first, "/HKEY_CASES/Players/" + op.getUniqueId(), q, "subject");
                    }
                }
                first = result(sb, first, "/HKEY_APPEALS/Players/" + q, q, "appellant");
            }
        }
        sb.append("]");
        json(ex, 200, sb.toString());
    }

    private void handleAction(final HttpExchange ex) throws IOException {
        requirePost(ex);
        final WebIdentity identity = identityOf(ex);
        if (identity == null) {
            json(ex, 401, error("unauthenticated"));
            return;
        }
        if (!identity.canWrite()) {
            json(ex, 403, error("write-role-required"));
            return;
        }
        final Map<String, String> body = body(ex);
        final String type = body.getOrDefault("type", "");
        final long id = safeLong(body.get("id"));
        final String reason = body.get("reason");

        // The synthetic sender carries the operator's name, so the audit trail attributes the action to a person; its authority is the scoped write-grant set, which cannot exceed a manual command by a moderator holding that set.
        final WebCommandSender actor = new WebCommandSender(plugin, identity.name(), WRITE_GRANTS::contains);

        log.info("web", "action '%s' id=%d by '%s'", type, id, identity.name());
        switch (type) {
            case "lift" -> {
                final LiftKind kind = LiftKind.parse(body.get("kind"));
                // An absent or unrecognised kind selects vacate, the kind the panel's lift control stands for.
                lift.lift(actor, id, kind != null ? kind : LiftKind.VACATE, reason);
            }
            // Both verdicts go through the decision path the command tree uses, so the pending guard, the recusals, the notifications, and the lift reason cannot diverge between the two entry points.
            case "appeal-accept" -> appealDecision.decide(actor, id, true, reason);
            case "appeal-deny" -> appealDecision.decide(actor, id, false, reason);
            case "enforce" -> {
                final String spec = body.getOrDefault("spec", "").trim();
                if (spec.isEmpty()) {
                    json(ex, 400, error("empty-spec"));
                    return;
                }
                try {
                    final ParsedCommand parsed = CommandParser.parse(CommandTokenizer.tokenize(spec));
                    final ResolvedSanction resolved = resolver.resolve(parsed, actor::hasPermission);
                    executor.execute(resolved, actor);
                } catch (final CommandParseException e) {
                    json(ex, 400, e.hasKey()
                            ? error(e.key().path())
                            : failure(MessageKey.ERROR_PARSE.path(), e.getMessage()));
                    return;
                } catch (final ResolveException e) {
                    json(ex, 400, e.hasKey()
                            ? error(e.key().path())
                            : failure(MessageKey.ERROR_RESOLVE.path(), e.getMessage()));
                    return;
                }
            }
            default -> {
                json(ex, 400, error("unknown-action"));
                return;
            }
        }
        json(ex, 202, "{\"queued\":true}");
    }

    // ----------------------------------------------------------------------
    // Sessions
    // ----------------------------------------------------------------------

    /** Opens a session for an identity and returns its identifier. */
    private String openSession(final WebIdentity identity, final long now) {
        sessions.values().removeIf(s -> s.expiresAt() <= now);
        // The session table is bounded; at the bound the session closest to expiry gives way, so a holder of a valid token cannot grow the table without limit.
        if (sessions.size() >= MAX_SESSIONS) {
            sessions.entrySet().stream()
                    .min(Comparator.comparingLong(e -> e.getValue().expiresAt()))
                    .ifPresent(e -> sessions.remove(e.getKey()));
        }
        final byte[] raw = new byte[32];
        random.nextBytes(raw);
        final String id = HexFormat.of().formatHex(raw);
        sessions.put(id, new Session(identity, now + SESSION_TTL_MS));
        return id;
    }

    /**
     * Resolves the identity of the session cookie carried by a request.
     *
     * @param ex the exchange
     * @return the identity, or null when the request carries no live session
     */
    private WebIdentity identityOf(final HttpExchange ex) {
        final List<String> cookies = ex.getRequestHeaders().getOrDefault("Cookie", List.of());
        for (final String header : cookies) {
            for (final String part : header.split(";")) {
                final String p = part.trim();
                if (!p.startsWith(COOKIE + "=")) {
                    continue;
                }
                final String id = p.substring(COOKIE.length() + 1);
                final Session session = sessions.get(id);
                if (session == null) {
                    return null;
                }
                if (session.expiresAt() <= System.currentTimeMillis()) {
                    sessions.remove(id, session);
                    return null;
                }
                return session.identity();
            }
        }
        return null;
    }

    // ----------------------------------------------------------------------
    // Request checks
    // ----------------------------------------------------------------------

    private static void requirePost(final HttpExchange ex) {
        if (!ex.getRequestMethod().equals("POST")) {
            throw new Refusal(405, "method-not-allowed");
        }
    }

    private static boolean declaresJson(final HttpExchange ex) {
        final String type = ex.getRequestHeaders().getFirst("Content-Type");
        return type != null && type.trim().toLowerCase(Locale.ROOT).startsWith("application/json");
    }

    /**
     * Validates where a state-changing request comes from.
     *
     * <p>A declared origin decides: it must be trusted, and the opaque origin {@code null}, which sandboxed frames and some redirects send, never is. Without an origin header the fetch-site metadata decides, and without that the referrer. A request carrying none of the three does not come from a current browser; it is admitted, and remains subject to the content-type requirement and the session check.
     *
     * @param ex the exchange
     * @return {@code true} when the request may proceed
     */
    private boolean originAllowed(final HttpExchange ex) {
        final String origin = ex.getRequestHeaders().getFirst("Origin");
        if (origin != null && !origin.isBlank()) {
            return trusted(origin.trim().toLowerCase(Locale.ROOT), ex);
        }
        final String site = ex.getRequestHeaders().getFirst("Sec-Fetch-Site");
        if (site != null && !site.isBlank()) {
            return site.trim().equalsIgnoreCase("same-origin");
        }
        final String referer = ex.getRequestHeaders().getFirst("Referer");
        if (referer != null && !referer.isBlank()) {
            try {
                final URI uri = URI.create(referer.trim());
                return uri.getScheme() != null && uri.getRawAuthority() != null
                        && trusted((uri.getScheme() + "://" + uri.getRawAuthority()).toLowerCase(Locale.ROOT), ex);
            } catch (final IllegalArgumentException malformed) {
                return false;
            }
        }
        return true;
    }

    /** Reports whether a lowercased origin is allowlisted or, with an empty allowlist, is the host the request was addressed to. */
    private boolean trusted(final String origin, final HttpExchange ex) {
        if (!config.allowedOrigins().isEmpty()) {
            return config.allowedOrigins().contains(origin);
        }
        final String host = ex.getRequestHeaders().getFirst("Host");
        final int scheme = origin.indexOf("://");
        return host != null && scheme > 0
                && origin.substring(scheme + 3).equals(host.trim().toLowerCase(Locale.ROOT));
    }

    /** Reads and parses the request body, refusing a body over the size bound or one that is not a flat JSON object. */
    private static Map<String, String> body(final HttpExchange ex) throws IOException {
        // One byte past the bound is requested, so an oversized body is detected without reading it whole.
        final byte[] raw = ex.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
        if (raw.length > MAX_BODY_BYTES) {
            throw new Refusal(413, "body-too-large");
        }
        try {
            return Json.parseFlat(new String(raw, StandardCharsets.UTF_8));
        } catch (final IllegalArgumentException malformed) {
            throw new Refusal(400, "malformed-body");
        }
    }

    // ----------------------------------------------------------------------
    // Serialisation
    // ----------------------------------------------------------------------

    /** Renders an error body carrying a machine identifier. */
    private static String error(final String code) {
        return "{\"error\":\"" + Json.esc(code) + "\"}";
    }

    /** Renders an error body carrying a machine identifier and the diagnostic of a validator that has no key. */
    private static String failure(final String code, final String detail) {
        return "{\"error\":\"" + Json.esc(code) + "\",\"detail\":\"" + Json.esc(detail) + "\"}";
    }

    private static String identityJson(final WebIdentity identity) {
        return "{\"role\":\"" + Json.esc(identity.role()) + "\",\"name\":\"" + Json.esc(identity.name()) + "\"}";
    }

    private String keyToJson(final HiveKey key) {
        final StringBuilder sb = new StringBuilder(512);
        sb.append("{\"path\":\"").append(Json.esc(key.path().toString()))
                .append("\",\"name\":\"").append(Json.esc(key.name()))
                .append("\",\"children\":[");
        boolean first = true;
        for (final HiveChild c : key.children()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append("{\"name\":\"").append(Json.esc(c.name()))
                    .append("\",\"label\":\"").append(Json.esc(c.display()))
                    .append("\",\"hasChildren\":").append(c.hasChildren()).append('}');
        }
        sb.append("],\"values\":[");
        first = true;
        for (final HiveValue vv : key.values()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append("{\"name\":\"").append(Json.esc(vv.name()))
                    .append("\",\"label\":\"").append(Json.esc(vv.caption()))
                    .append("\",\"type\":\"").append(vv.type().name())
                    .append("\",\"display\":\"").append(Json.esc(vv.display()))
                    .append("\",\"raw\":\"").append(Json.esc(vv.raw()))
                    .append("\",\"link\":").append(vv.link() == null ? "null"
                            : "\"" + Json.esc(vv.link()) + "\"")
                    .append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private boolean result(final StringBuilder sb, final boolean first, final String path,
                           final String label, final String kind) {
        if (!first) {
            sb.append(',');
        }
        sb.append("{\"path\":\"").append(Json.esc(path))
                .append("\",\"label\":\"").append(Json.esc(label))
                .append("\",\"kind\":\"").append(Json.esc(kind)).append("\"}");
        return false;
    }

    // ----------------------------------------------------------------------
    // Transport helpers
    // ----------------------------------------------------------------------

    /**
     * Waits for a storage stage under the request bound.
     *
     * @param stage the stage
     * @param <T>   the result type
     * @return the stage result
     * @throws Refusal with status 504 when the bound passes, or 503 when the waiting thread is interrupted by shutdown
     */
    private static <T> T await(final CompletableFuture<T> stage) {
        try {
            return stage.get(AWAIT_SECONDS, TimeUnit.SECONDS);
        } catch (final TimeoutException slow) {
            // The stage keeps running on the storage scheduler; only this request stops waiting for it.
            throw new Refusal(504, "storage-timeout");
        } catch (final InterruptedException stopping) {
            Thread.currentThread().interrupt();
            throw new Refusal(503, "interrupted");
        } catch (final ExecutionException failed) {
            // Rethrown unchecked so the dispatcher logs the cause and answers 500 without exposing it.
            throw new IllegalStateException(failed.getCause() != null ? failed.getCause() : failed);
        }
    }

    private static String clientAddress(final HttpExchange ex) {
        final InetSocketAddress remote = ex.getRemoteAddress();
        return remote == null || remote.getAddress() == null
                ? "unknown" : remote.getAddress().getHostAddress();
    }

    private Map<String, String> query(final HttpExchange ex) {
        final Map<String, String> out = new HashMap<>();
        final String raw = ex.getRequestURI().getRawQuery();
        if (raw == null) {
            return out;
        }
        for (final String pair : raw.split("&")) {
            final int eq = pair.indexOf('=');
            if (eq > 0) {
                out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    private void json(final HttpExchange ex, final int code, final String body) throws IOException {
        serve(ex, code, "application/json; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
    }

    private void serve(final HttpExchange ex, final int code, final String type, final byte[] body)
            throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.sendResponseHeaders(code, body.length);
        try (final OutputStream os = ex.getResponseBody()) {
            os.write(body);
        }
    }

    /**
     * Renders the client interface strings as one flat JSON object: every key of the panel namespace, addressed by its path without the namespace prefix. The strings are rendered per request in the default locale, so a bundle reload takes effect without a restart.
     */
    private String interfaceStrings() {
        final StringBuilder sb = new StringBuilder(2048).append('{');
        for (final MessageKey key : MessageKey.values()) {
            if (!key.path().startsWith(UI_PREFIX)) {
                continue;
            }
            if (sb.length() > 1) {
                sb.append(',');
            }
            sb.append('"').append(Json.esc(key.path().substring(UI_PREFIX.length()))).append("\":\"")
                    .append(Json.esc(messages.plain((String) null, key))).append('"');
        }
        return sb.append('}').toString();
    }

    private byte[] asset(final String resource) throws IOException {
        try (final var in = getClass().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("missing embedded asset " + resource);
            }
            return in.readAllBytes();
        }
    }

    private static long safeLong(final String s) {
        try {
            return s == null ? -1L : Long.parseLong(s.trim());
        } catch (final NumberFormatException e) {
            return -1L;
        }
    }
}