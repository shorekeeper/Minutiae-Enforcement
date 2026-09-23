package org.synergyst.minutiae.maintenance;

import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.synergyst.minutiae.behaviour.BehaviourEffects;
import org.synergyst.minutiae.behaviour.BehaviourManager;
import org.synergyst.minutiae.fingerprint.FingerprintEngine;
import org.synergyst.minutiae.fingerprint.SessionRegistry;
import org.synergyst.minutiae.lifecycle.LifecycleComponent;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.RetentionConfig;
import org.synergyst.minutiae.storage.Storage;

/**
 * Periodic background maintenance.
 *
 * <p>Three concerns run on the sweep tick and two on coarser multiples of it.
 * Every tick deactivates sanctions whose temporal window has elapsed, evicts
 * stale fingerprint sessions, sweeps fully-expired behavioural records, and
 * reconciles concealment for online players. On its own multiple the tick
 * rebuilds the fingerprint frequency aggregate, and on another the tick prunes
 * rows past their retention horizons.
 *
 * <p>Coarse work is scheduled by counter rather than by a second timer: one
 * timer keeps the ordering of storage operations deterministic and avoids two
 * tasks contending for the connection pool.
 *
 * <p>The task runs on the main thread because it consults the online-player set
 * and manipulates cross-player visibility. Every storage operation it triggers is
 * dispatched to the asynchronous scheduler and observed through a completion
 * stage, so no tick blocks on I/O.
 */
public final class MaintenanceService implements LifecycleComponent {

    private final KernelLogger log;
    private final JavaPlugin plugin;
    private final Storage storage;
    private final SessionRegistry sessions;
    private final BehaviourManager behaviour;
    private final BehaviourEffects effects;
    private final FingerprintEngine fingerprint;
    private final RetentionConfig retention;

    private final long intervalTicks;
    private final long sessionGraceMillis;
    private final long refreshEverySweeps;
    private final long pruneEverySweeps;

    private long sweepsSinceRefresh;
    private long sweepsSincePrune;
    private BukkitTask task;

    /**
     * Creates the maintenance service.
     *
     * @param log                 diagnostic logger
     * @param plugin              owning plugin, for scheduling and world access
     * @param storage             persistence backend
     * @param sessions            fingerprint session registry to evict from
     * @param behaviour           behavioural state manager to sweep
     * @param effects             behavioural effects, for concealment reconcile
     * @param fingerprint         fingerprint engine, for frequency refresh
     * @param retention           retention configuration governing the prune
     * @param intervalSeconds     sweep period in seconds, floored at one second
     * @param sessionGraceSeconds session retention grace in seconds
     * @param refreshSeconds      frequency-aggregate rebuild period in seconds
     */
    public MaintenanceService(final KernelLogger log,
                              final JavaPlugin plugin,
                              final Storage storage,
                              final SessionRegistry sessions,
                              final BehaviourManager behaviour,
                              final BehaviourEffects effects,
                              final FingerprintEngine fingerprint,
                              final RetentionConfig retention,
                              final long intervalSeconds,
                              final long sessionGraceSeconds,
                              final long refreshSeconds) {
        this.log = log;
        this.plugin = plugin;
        this.storage = storage;
        this.sessions = sessions;
        this.behaviour = behaviour;
        this.effects = effects;
        this.fingerprint = fingerprint;
        this.retention = retention;
        this.intervalTicks = Math.max(1L, intervalSeconds) * 20L;
        this.sessionGraceMillis = Math.max(0L, sessionGraceSeconds) * 1000L;
        // Coarse cadences are expressed as whole sweeps, floored at one so that a
        // configured period shorter than the sweep period collapses to every tick.
        this.refreshEverySweeps =
                Math.max(1L, (Math.max(1L, refreshSeconds) * 20L) / this.intervalTicks);
        this.pruneEverySweeps =
                Math.max(1L, (retention.intervalMinutes() * 60L * 20L) / this.intervalTicks);
    }

    @Override
    public String tag() {
        return "maintenance";
    }

    @Override
    public void boot() {
        this.task = plugin.getServer().getScheduler().runTaskTimer(
                plugin, this::sweep, intervalTicks, intervalTicks);
        log.info("maintenance", "sweeper scheduled every %d tick(s); refresh every %d sweep(s);"
                        + " prune %s every %d sweep(s)",
                intervalTicks, refreshEverySweeps,
                retention.enabled() ? "enabled" : "disabled", pruneEverySweeps);
    }

    @Override
    public void shutdown() {
        if (task != null) {
            task.cancel();
        }
    }

    private void sweep() {
        final long now = System.currentTimeMillis();

        storage.deactivateExpired(now).whenComplete((result, err) -> {
            if (err != null) {
                log.warn("maintenance", "expiry sweep failed: %s", err.getMessage());
                return;
            }
            if (result.mutated()) {
                log.info("maintenance", "expiry sweep: %d expired, %d stay(s) lapsed,"
                                + " %d suspension(s) lapsed",
                        result.expired(), result.staysLapsed(), result.suspensionsLapsed());
            }
        });

        final int evicted = sessions.evictStale(now, sessionGraceMillis);
        final int removed = behaviour.sweepExpired(now);

        // The emptiness guard keeps the idle case to one map read; without any
        // behavioural state there is nothing to reveal.
        if (!behaviour.isEmpty()) {
            for (final Player player : plugin.getServer().getOnlinePlayers()) {
                effects.reconcileConcealment(player, now);
            }
        }

        if (++sweepsSinceRefresh >= refreshEverySweeps) {
            sweepsSinceRefresh = 0L;
            fingerprint.refreshFrequencies(now);
        }

        if (retention.enabled() && ++sweepsSincePrune >= pruneEverySweeps) {
            sweepsSincePrune = 0L;
            storage.pruneRetention(retention, now).whenComplete((result, err) -> {
                if (err != null) {
                    log.warn("maintenance", "retention prune failed: %s", err.getMessage());
                    return;
                }
                if (result.mutated()) {
                    log.info("maintenance", "retention prune removed %d row(s):"
                                    + " signals=%d transcripts=%d sessions=%d audit=%d"
                                    + " firings=%d addresses=%d",
                            result.total(), result.signals(), result.transcripts(),
                            result.sessions(), result.audit(), result.firings(),
                            result.addresses());
                }
            });
        }

        if (evicted > 0 || removed > 0) {
            log.trace("maintenance", "swept %d session(s), %d behaviour record(s)",
                    evicted, removed);
        }
    }
}