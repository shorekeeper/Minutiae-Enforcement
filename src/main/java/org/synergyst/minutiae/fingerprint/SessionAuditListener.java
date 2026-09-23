package org.synergyst.minutiae.fingerprint;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.Storage;

import java.time.Instant;
import java.time.ZoneId;

/**
 * Records the temporal and address audit trail that backs the session
 * correlation heuristic and address-based investigation.
 *
 * <p>On join an open session interval is created, the join hour is folded into
 * the account's hour-of-day histogram, and the connecting address is recorded
 * against the account. On quit every open interval for the account is closed at
 * the current time.
 *
 * <p>The address record is distinct from a fingerprint signal: a signal is
 * captured only when a sanction is issued and is scored against the evidence
 * model, whereas the address record accumulates on every connection and serves
 * investigation of an account's connection history irrespective of any sanction.
 *
 * <p>All persistence is dispatched through the asynchronous storage scheduler;
 * the handlers touch no blocking call on the main thread. Interval bookkeeping is
 * idempotent under an unclean shutdown: an interval left open by a crash is
 * treated by every consumer as ending at the current time and is closed on the
 * account's next quit.
 */
public final class SessionAuditListener implements Listener {

    private final KernelLogger log;
    private final Storage storage;

    public SessionAuditListener(final KernelLogger log, final Storage storage) {
        this.log = log;
        this.storage = storage;
    }

    /**
     * Opens a session interval, records the join hour, and records the address.
     *
     * @param event the join event
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(final PlayerJoinEvent event) {
        final Player player = event.getPlayer();
        final String uuid = player.getUniqueId().toString();
        final long now = System.currentTimeMillis();

        // The address string mirrors the fingerprint session so that handoff
        // detection can constrain transitions to a shared address.
        final String ip = player.getAddress() != null && player.getAddress().getAddress() != null
                ? player.getAddress().getAddress().getHostAddress() : null;

        storage.openSessionInterval(uuid, ip, now)
                .exceptionally(err -> {
                    log.warn("fingerprint", "session open failed for %s: %s",
                            player.getName(), err.getMessage());
                    return -1L;
                });

        if (ip != null) {
            storage.recordAddress(uuid, ip, now)
                    .exceptionally(err -> {
                        log.warn("fingerprint", "address record failed for %s: %s",
                                player.getName(), err.getMessage());
                        return null;
                    });
        }

        // The observation is binned by local hour of day. The server zone is
        // used, so the histogram reflects the schedule as the server observes
        // it, which is the frame in which two accounts are compared.
        final int hour = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).getHour();
        storage.recordActivityHour(uuid, hour).exceptionally(err -> null);
    }

    /**
     * Closes every open session interval for the departing account.
     *
     * @param event the quit event
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(final PlayerQuitEvent event) {
        storage.closeSessionIntervals(event.getPlayer().getUniqueId().toString(),
                        System.currentTimeMillis())
                .exceptionally(err -> {
                    log.warn("fingerprint", "session close failed for %s: %s",
                            event.getPlayer().getName(), err.getMessage());
                    return 0;
                });
    }
}