package org.synergyst.minutiae.dispatch;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerEditBookEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.synergyst.minutiae.engine.EventFacts;
import org.synergyst.minutiae.engine.EventKind;

import java.util.Locale;
import java.util.Map;

/**
 * Translates player activity events into dispatch facts: commands, block placement, death and kill, disconnection, sign edits, anvil renames, and book edits.
 *
 * <p>Every handler runs at monitor priority and never mutates its event: engine effects are expressed through issued sanctions, not by suppressing the triggering action. Each handler returns before building any fact when no rule is bound to its event kind, so an unused kind costs one map read per event.
 *
 * <p>All handlers run on the server main thread. A player death publishes up to two events: {@code DEATH} with the deceased as subject, and {@code KILL} with the killer as subject when a player killer exists.
 */
public final class PlayerActivityListener implements Listener {

    private final DispatchEngine engine;
    private final PlainTextComponentSerializer plain = PlainTextComponentSerializer.plainText();

    /**
     * Creates the listener.
     *
     * @param engine the dispatch engine receiving the facts
     */
    public PlayerActivityListener(final DispatchEngine engine) {
        this.engine = engine;
    }

    /** Publishes a command invocation as a lowercased root and the remaining argument text. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCommand(final PlayerCommandPreprocessEvent event) {
        if (unbound(EventKind.COMMAND)) {
            return;
        }
        final String message = event.getMessage();
        final int start = message.startsWith("/") ? 1 : 0;
        int end = start;
        while (end < message.length() && !Character.isWhitespace(message.charAt(end))) {
            end++;
        }
        publish(EventKind.COMMAND, event.getPlayer(), Map.of(
                "command", message.substring(start, end).toLowerCase(Locale.ROOT),
                "args", message.substring(end).trim()));
    }

    /** Publishes a block placement with the placed material name. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(final BlockPlaceEvent event) {
        if (unbound(EventKind.PLACE)) {
            return;
        }
        publish(EventKind.PLACE, event.getPlayer(), Map.of("block", event.getBlockPlaced().getType().name()));
    }

    /** Publishes a death for the deceased and, when a player killer exists, a kill for the killer. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(final PlayerDeathEvent event) {
        final Player victim = event.getEntity();
        final Player killer = victim.getKiller();
        if (!unbound(EventKind.DEATH)) {
            final EntityDamageEvent last = victim.getLastDamageCause();
            publish(EventKind.DEATH, victim, Map.of(
                    "killer", killer == null ? "" : killer.getUniqueId().toString(),
                    "cause", last == null ? "" : last.getCause().name()));
        }
        if (killer != null && !unbound(EventKind.KILL)) {
            publish(EventKind.KILL, killer, Map.of("victim", victim.getUniqueId().toString()));
        }
    }

    /** Publishes a disconnection. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(final PlayerQuitEvent event) {
        if (unbound(EventKind.QUIT)) {
            return;
        }
        publish(EventKind.QUIT, event.getPlayer(), Map.of());
    }

    /** Publishes a sign edit with its lines joined by a newline. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSign(final SignChangeEvent event) {
        if (unbound(EventKind.SIGN)) {
            return;
        }
        final StringBuilder text = new StringBuilder(64);
        for (final Component line : event.lines()) {
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append(plain.serialize(line));
        }
        publish(EventKind.SIGN, event.getPlayer(), Map.of("text", text.toString()));
    }

    /** Publishes an anvil rename preview. An empty rename text carries nothing to judge and is not published. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onAnvil(final PrepareAnvilEvent event) {
        if (unbound(EventKind.ANVIL) || !(event.getView().getPlayer() instanceof Player player)) {
            return;
        }
        final String name = event.getView().getRenameText();
        if (name == null || name.isEmpty()) {
            return;
        }
        publish(EventKind.ANVIL, player, Map.of("name", name));
    }

    /** Publishes a book edit with the new title and page count. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBook(final PlayerEditBookEvent event) {
        if (unbound(EventKind.BOOK)) {
            return;
        }
        final Component title = event.getNewBookMeta().title();
        publish(EventKind.BOOK, event.getPlayer(), Map.of(
                "title", title == null ? "" : plain.serialize(title),
                "pages", (long) event.getNewBookMeta().getPageCount()));
    }

    private boolean unbound(final EventKind kind) {
        return engine.rulesFor(kind).isEmpty();
    }

    private void publish(final EventKind kind, final Player subject, final Map<String, Object> fields) {
        engine.handle(new EventFacts(kind, subject.getUniqueId(), subject.getName(), fields));
    }
}