package org.synergyst.minutiae.dispatch;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.command.dsl.Args;
import org.synergyst.minutiae.command.dsl.Ctx;
import org.synergyst.minutiae.command.dsl.Node;
import org.synergyst.minutiae.engine.EventFacts;
import org.synergyst.minutiae.engine.EventKind;
import org.synergyst.minutiae.lang.diag.Diagnostic;
import org.synergyst.minutiae.lang.diag.Severity;
import org.synergyst.minutiae.message.Arg;
import org.synergyst.minutiae.message.MessageKey;
import org.synergyst.minutiae.message.MessageService;
import org.synergyst.minutiae.storage.Storage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Command surface of the dispatch engine: rule enumeration, breaker management, source validation, runtime arming, and event simulation.
 *
 * <p>The {@code list} form enumerates armed rules per automaton with their breaker state. The {@code rearm} form closes an open breaker so that an automaton recovers without waiting out its cooldown. The {@code validate} form plans one definition source without publishing anything and reports its diagnostics with the offending source line. The {@code arm} and {@code disarm} forms record a runtime arming decision that takes precedence over configuration and survives a restart. The {@code simulate} form constructs synthetic facts from operator input and dispatches them through the engine's simulation path, which evaluates every candidate in forced dry-run without consuming window, sequence, throttle, or breaker state.
 *
 * <p>Validation reads files and arming writes storage; both run on the asynchronous scheduler and reply from its threads.
 */
public final class AlamCommand {

    private static final String PERMISSION = "minutiae.command.alam";
    private static final String PERMISSION_REARM = "minutiae.command.alam.rearm";
    private static final String PERMISSION_VALIDATE = "minutiae.command.alam.validate";
    private static final String PERMISSION_ARM = "minutiae.command.alam.arm";

    /** Diagnostics shown per validation; the closing summary always carries the full totals. */
    private static final int MAX_LINES = 24;

    private final DispatchEngine engine;
    private final AlamService alam;
    private final Storage storage;
    private final AsyncScheduler scheduler;
    private final MessageService messages;

    /**
     * Creates the command surface.
     *
     * @param engine    the dispatch engine
     * @param alam      the definition loader, for validation
     * @param storage   persistence backend, for arming decisions
     * @param scheduler asynchronous scheduler on which validation runs
     * @param messages  localisation service
     */
    public AlamCommand(final DispatchEngine engine, final AlamService alam, final Storage storage,
                       final AsyncScheduler scheduler, final MessageService messages) {
        this.engine = engine;
        this.alam = alam;
        this.storage = storage;
        this.scheduler = scheduler;
        this.messages = messages;
    }

    /**
     * Builds the command tree.
     *
     * @return the root node
     */
    public Node tree() {
        return Node.literal("alam")
                .permission(PERMISSION)
                .executes(this::list)
                .then(Node.literal("list").executes(this::list))
                .then(Node.literal("rearm")
                        .permission(PERMISSION_REARM)
                        .executes(this::rearmAll)
                        .then(Node.argument("automaton", Args.word())
                                .suggests(ctx -> List.copyOf(engine.automata()))
                                .executes(this::rearmOne)))
                .then(Node.literal("validate")
                        .permission(PERMISSION_VALIDATE)
                        .then(Node.argument("file", Args.greedy())
                                // Suggestions come from the loaded units held in memory; the suggestion path never touches the file system.
                                .suggests(ctx -> alam.origins())
                                .executes(this::validate)))
                .then(Node.literal("arm")
                        .permission(PERMISSION_ARM)
                        .then(Node.argument("automaton", Args.word())
                                .suggests(ctx -> List.copyOf(engine.automata()))
                                .executes(ctx -> arm(ctx, true))))
                .then(Node.literal("disarm")
                        .permission(PERMISSION_ARM)
                        .then(Node.argument("automaton", Args.word())
                                .suggests(ctx -> List.copyOf(engine.automata()))
                                .executes(ctx -> arm(ctx, false))))
                .then(Node.literal("simulate")
                        .then(Node.argument("kind", Args.word())
                                .suggests(ctx -> List.of("chat", "break", "login", "evasion", "command", "place",
                                        "death", "kill", "quit", "sign", "anvil", "book"))
                                .then(Node.argument("subject", Args.word())
                                        .suggests(ctx -> onlineNames())
                                        .executes(ctx -> simulate(ctx, ""))
                                        .then(Node.argument("data", Args.greedy())
                                                .executes(ctx -> simulate(ctx, ctx.str("data")))))));
    }

    private void list(final Ctx ctx) {
        messages.send(ctx.sender(), MessageKey.ALAM_LIST_HEADER,
                Arg.n("count", engine.ruleCount()));
        for (final String automaton : engine.automata()) {
            final boolean open = engine.isTripped(automaton);
            for (final ArmedRule rule : engine.rulesOf(automaton)) {
                messages.send(ctx.sender(),
                        open ? MessageKey.ALAM_LIST_ENTRY_TRIPPED : MessageKey.ALAM_LIST_ENTRY,
                        Arg.s("automaton", automaton),
                        Arg.s("rule", rule.plan().name()),
                        Arg.s("event", rule.plan().primaryKind().name()),
                        Arg.n("stages", rule.plan().eventKinds().length));
            }
        }
    }

    private void rearmOne(final Ctx ctx) {
        final String automaton = ctx.str("automaton");
        if (engine.rearm(automaton)) {
            messages.send(ctx.sender(), MessageKey.ALAM_REARM_DONE,
                    Arg.s("automaton", automaton));
        } else {
            messages.send(ctx.sender(), MessageKey.ALAM_REARM_NOT_TRIPPED,
                    Arg.s("automaton", automaton));
        }
    }

    private void rearmAll(final Ctx ctx) {
        messages.send(ctx.sender(), MessageKey.ALAM_REARM_ALL,
                Arg.n("count", engine.rearmAll()));
    }

    private void validate(final Ctx ctx) {
        final String file = ctx.str("file").trim();
        final CommandSender to = ctx.sender();
        scheduler.supply(() -> alam.validate(file)).whenComplete((result, err) -> {
            if (err != null || result == null) {
                messages.send(to, MessageKey.ALAM_VALIDATE_UNREADABLE, Arg.s("file", file));
                return;
            }
            int errors = 0;
            int warnings = 0;
            int shown = 0;
            for (final Diagnostic d : result.diagnostics()) {
                if (d.severity() == Severity.ERROR) {
                    errors++;
                } else {
                    warnings++;
                }
                if (shown++ >= MAX_LINES) {
                    continue;
                }
                messages.send(to, MessageKey.ALAM_VALIDATE_LINE,
                        Arg.s("code", d.code()),
                        Arg.n("line", d.line()),
                        Arg.n("column", d.column()),
                        Arg.s("message", d.message()));
                if (d.snippet() != null) {
                    messages.send(to, MessageKey.ALAM_VALIDATE_SOURCE, Arg.c("source", marked(d.snippet())));
                }
            }
            messages.send(to, result.ok() ? MessageKey.ALAM_VALIDATE_OK : MessageKey.ALAM_VALIDATE_FAIL,
                    Arg.s("file", file), Arg.n("errors", errors), Arg.n("warnings", warnings));
        });
    }

    /**
     * Renders the source line of a snippet with the character under the caret marked. The chat font is proportional, so a caret on a second line would not land under its column; the mark is carried by the character itself.
     */
    private static Component marked(final String snippet) {
        final int nl = snippet.indexOf('\n');
        final String source = nl < 0 ? snippet : snippet.substring(0, nl);
        final int mark = nl < 0 ? -1 : snippet.length() - nl - 2;
        if (mark < 0 || mark >= source.length()) {
            return Component.text(source, NamedTextColor.DARK_GRAY);
        }
        return Component.text(source.substring(0, mark), NamedTextColor.DARK_GRAY)
                .append(Component.text(source.substring(mark, mark + 1), NamedTextColor.RED,
                        TextDecoration.UNDERLINED))
                .append(Component.text(source.substring(mark + 1), NamedTextColor.DARK_GRAY));
    }

    private void arm(final Ctx ctx, final boolean armed) {
        final String automaton = ctx.str("automaton");
        final CommandSender to = ctx.sender();
        if (engine.rulesOf(automaton).isEmpty()) {
            messages.send(to, MessageKey.ALAM_ARM_UNKNOWN, Arg.s("automaton", automaton));
            return;
        }
        final long now = System.currentTimeMillis();
        // The decision takes effect only once it is persisted, so the running posture never diverges from the one a restart would load.
        storage.saveArming(automaton, armed, to.getName(), now).whenComplete((ignored, err) -> {
            if (err != null) {
                messages.send(to, MessageKey.ERROR_COMMAND, Arg.s("error", rootMessage(err)));
                return;
            }
            engine.safety().overlay().set(automaton, armed);
            storage.recordAudit(null, armed ? "ALAM_ARM" : "ALAM_DISARM", to.getName(), now, automaton)
                    .exceptionally(auditErr -> null);
            messages.send(to, armed ? MessageKey.ALAM_ARM_DONE : MessageKey.ALAM_DISARM_DONE,
                    Arg.s("automaton", automaton));
        });
    }

    private void simulate(final Ctx ctx, final String data) {
        final EventKind kind = EventKind.parse(ctx.str("kind"));
        if (kind == null) {
            messages.send(ctx.sender(), MessageKey.ALAM_SIM_UNKNOWN_KIND,
                    Arg.s("kind", ctx.str("kind")));
            return;
        }
        final String name = ctx.str("subject");
        engine.simulate(new EventFacts(kind, resolveUuid(name), name,
                factsFor(kind, data)), ctx.sender());
    }

    private Map<String, Object> factsFor(final EventKind kind, final String data) {
        final Map<String, Object> facts = new HashMap<>(4);
        switch (kind) {
            case CHAT -> {
                facts.put("message", data);
                facts.put("length", (long) data.length());
            }
            case BREAK -> facts.put("block",
                    data.isEmpty() ? "STONE" : data.toUpperCase(Locale.ROOT));
            case LOGIN -> facts.put("ip", data.isEmpty() ? "127.0.0.1" : data);
            case EVASION -> {
                double score = 1.0d;
                try {
                    score = Double.parseDouble(data);
                } catch (final NumberFormatException ignored) {
                    // The default score is retained.
                }
                facts.put("score", score);
                facts.put("banned", "");
            }
            case COMMAND -> {
                final int space = data.indexOf(' ');
                facts.put("command", (space < 0 ? data : data.substring(0, space)).toLowerCase(Locale.ROOT));
                facts.put("args", space < 0 ? "" : data.substring(space + 1).trim());
            }
            case PLACE -> facts.put("block", data.isEmpty() ? "STONE" : data.toUpperCase(Locale.ROOT));
            case DEATH -> {
                facts.put("killer", "");
                facts.put("cause", data.isEmpty() ? "CUSTOM" : data.toUpperCase(Locale.ROOT));
            }
            case KILL -> facts.put("victim", data);
            case QUIT -> {
                // The event carries no fields beyond its subject.
            }
            case SIGN -> facts.put("text", data);
            case ANVIL -> facts.put("name", data);
            case BOOK -> {
                facts.put("title", data);
                facts.put("pages", 1L);
            }
        }
        return facts;
    }

    private static UUID resolveUuid(final String name) {
        final Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            return online.getUniqueId();
        }
        final OfflinePlayer offline = Bukkit.getOfflinePlayerIfCached(name);
        return offline != null ? offline.getUniqueId() : null;
    }

    private static List<String> onlineNames() {
        final List<String> names = new ArrayList<>();
        for (final Player p : Bukkit.getOnlinePlayers()) {
            names.add(p.getName());
        }
        return names;
    }

    private static String rootMessage(final Throwable t) {
        Throwable c = t;
        while (c.getCause() != null) {
            c = c.getCause();
        }
        final String m = c.getMessage();
        return m != null ? m : c.getClass().getSimpleName();
    }
}