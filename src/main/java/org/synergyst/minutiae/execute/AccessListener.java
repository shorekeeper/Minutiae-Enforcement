package org.synergyst.minutiae.execute;

import net.kyori.adventure.text.Component;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.synergyst.minutiae.behaviour.Behaviour;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.message.Arg;
import org.synergyst.minutiae.message.MessageKey;
import org.synergyst.minutiae.message.MessageService;
import org.synergyst.minutiae.storage.ActiveBan;
import org.synergyst.minutiae.storage.Storage;

import java.util.concurrent.TimeUnit;

/**
 * Denies connection to players under an active suspension or custody.
 *
 * <p>The check runs on the asynchronous pre-login thread and waits for the storage query under a fixed timeout. A query failure or timeout is logged and the login permitted, so a storage fault never locks out the player base.
 *
 * <p>The refusal screen names the reason, the measure, and the case number, and for a sanction that may be contested it adds how to contest it. A refused player cannot run commands, so that line refers the player to staff rather than to a command. The screen is rendered in the default locale, since no player-specific locale is available before login completes.
 */
public final class AccessListener implements Listener {

    private static final long ACCESS_TIMEOUT_MS = 3_000L;

    private final KernelLogger log;
    private final Storage storage;
    private final MessageService messages;

    /**
     * Creates the guard.
     *
     * @param log      diagnostic logger
     * @param storage  persistence backend
     * @param messages localisation service
     */
    public AccessListener(final KernelLogger log, final Storage storage, final MessageService messages) {
        this.log = log;
        this.storage = storage;
        this.messages = messages;
    }

    /**
     * Refuses a login blocked by an active sanction.
     *
     * @param event the pre-login event
     */
    @EventHandler(priority = EventPriority.LOW)
    public void onPreLogin(final AsyncPlayerPreLoginEvent event) {
        final long now = System.currentTimeMillis();
        final ActiveBan ban;
        try {
            ban = storage.activeConnectionBan(event.getUniqueId().toString(), now)
                    .get(ACCESS_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (final Exception e) {
            log.error("access", e, "connection ban lookup failed or timed out for %s; permitting", event.getName());
            return;
        }
        if (ban == null) {
            return;
        }
        // A shadowed suspension or custody admits the player, who is then isolated on join, so the sanction is not revealed at the door.
        if (Behaviour.SHADOWED.in(ban.behaviourMask())) {
            return;
        }

        final MessageKey measureKey = MessageKey.measureKey(ban.measure());
        final String reason = ban.reason() != null ? ban.reason()
                : (measureKey != null ? messages.plain((String) null, measureKey) : ban.measure());
        final Component refusal = messages.render(null, MessageKey.ACCESS_BANNED,
                Arg.s("reason", reason),
                Arg.measure(ban.measure()),
                Arg.n("id", ban.id()));
        final Component screen = ban.appealable()
                ? refusal.append(Component.newline()).append(Component.newline())
                .append(messages.render(null, MessageKey.ACCESS_APPEAL_HINT, Arg.n("id", ban.id())))
                : refusal;
        event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, screen);
    }
}