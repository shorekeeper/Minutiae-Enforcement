package org.synergyst.minutiae.execute;

import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.synergyst.minutiae.behaviour.Behaviour;
import org.synergyst.minutiae.behaviour.BehaviourEffects;
import org.synergyst.minutiae.behaviour.BehaviourManager;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.message.Arg;
import org.synergyst.minutiae.message.MessageKey;
import org.synergyst.minutiae.message.MessageService;
import org.synergyst.minutiae.net.NetworkBus;
import org.synergyst.minutiae.resolve.ResolvedSanction;
import org.synergyst.minutiae.storage.AmendResult;
import org.synergyst.minutiae.storage.BehaviourRow;
import org.synergyst.minutiae.storage.Storage;

import java.util.UUID;

/**
 * Applies the enforcement mechanism of a persisted sanction: the behavioural constraints, the removal of the subject, the notice shown to the subject, and the propagation of both to the other instances of a network.
 *
 * <p>A stayed or suspended sanction applies nothing. A shadowed sanction is applied without a notice and without a removal, since either would reveal it. The reason shown to the subject falls back to the measure's display name in the subject's locale; persisted state keeps the canonical raw measure name, because a stored string cannot be re-localised per viewer.
 *
 * <p>Every method touches entities and must run on the server main thread.
 */
public final class MechanismApplier {

    private final KernelLogger log;
    private final Storage storage;
    private final MessageService messages;
    private final BehaviourManager behaviourManager;
    private final BehaviourEffects behaviourEffects;
    private final NetworkBus network;
    private final JavaPlugin plugin;

    /**
     * Creates the applier.
     *
     * @param log              diagnostic logger
     * @param storage          persistence backend, for reloading behavioural state after an amendment
     * @param messages         localisation service
     * @param behaviourManager behavioural state store
     * @param behaviourEffects behavioural effects
     * @param network          directive publication surface
     * @param plugin           owning plugin, for player lookup and main-thread scheduling
     */
    public MechanismApplier(final KernelLogger log,
                            final Storage storage,
                            final MessageService messages,
                            final BehaviourManager behaviourManager,
                            final BehaviourEffects behaviourEffects,
                            final NetworkBus network,
                            final JavaPlugin plugin) {
        this.log = log;
        this.storage = storage;
        this.messages = messages;
        this.behaviourManager = behaviourManager;
        this.behaviourEffects = behaviourEffects;
        this.network = network;
        this.plugin = plugin;
    }

    /**
     * Derives the behavioural constraint mask of a sanction from its effective measure and its explicit annotations.
     *
     * @param r       the resolved sanction
     * @param measure the effective measure
     * @return the constraint mask
     */
    public static long behaviourMaskOf(final ResolvedSanction r, final Measure measure) {
        long mask = 0L;
        switch (measure) {
            case MUTE -> mask |= Behaviour.MUTED.bit();
            case QUARANTINE -> mask |= Behaviour.QUARANTINED.bit();
            default -> {
                // The remaining measures carry no behavioural constraint of their own.
            }
        }
        if (r.explicit().containsKey("shadow")) {
            mask |= Behaviour.SHADOWED.bit();
        }
        if (r.explicit().containsKey("ghost")) {
            mask |= Behaviour.GHOSTED.bit();
        }
        if (r.explicit().containsKey("rubberband")) {
            mask |= Behaviour.RUBBERBAND.bit();
        }
        return mask;
    }

    /**
     * Applies a persisted sanction to its subject on this instance and publishes the directives the other instances require.
     *
     * @param uuid    the subject account
     * @param r       the resolved sanction
     * @param outcome the persisted outcome
     */
    public void apply(final UUID uuid, final ResolvedSanction r, final ExecutionOutcome outcome) {
        // A sanction that awaits its second signature imposes nothing; its effects are applied when the signature is given.
        if (outcome.stayed() || outcome.suspended() || outcome.unsigned()) {
            return;
        }
        final Measure measure = outcome.effectiveMeasure();
        final long mask = outcome.behaviourMask();
        final boolean shadowed = Behaviour.SHADOWED.in(mask);
        // The recorded reason keeps the canonical raw fallback, since it is persisted state; the player-facing fallback is localised per recipient.
        final String recordedReason = r.reason() != null ? r.reason() : measure.name();

        if (mask != 0L) {
            behaviourManager.apply(uuid, mask, outcome.expiresAt(), recordedReason);
        }

        final Player online = plugin.getServer().getPlayer(uuid);
        switch (measure) {
            case WARN, CENSURE -> {
                if (online != null) {
                    messages.send(online, MessageKey.MECHANISM_WARN,
                            Arg.s("reason", displayReason(online, r, measure)));
                }
            }
            case KICK -> {
                if (online != null) {
                    kick(online, displayReason(online, r, measure));
                }
            }
            case SUSPENSION, CUSTODY -> {
                if (online != null && !shadowed) {
                    kick(online, displayReason(online, r, measure));
                }
            }
            case MUTE, QUARANTINE -> {
                // The subject is told what was imposed and under which case number. A shadowed sanction stays unannounced: the notice would reveal it.
                if (online != null && !shadowed) {
                    messages.send(online, MessageKey.MECHANISM_NOTICE,
                            Arg.measure(measure.name()),
                            Arg.duration(outcome.finalDuration()),
                            Arg.s("reason", displayReason(online, r, measure)),
                            Arg.n("id", outcome.banId()));
                }
            }
        }

        // The route to contest is shown only where the subject stays connected to read it; a measure that removes the subject shows its case number on the refusal screen instead.
        if (online != null && !shadowed && r.flags().appealable()
                && measure != Measure.KICK && !measure.blocksConnection()) {
            messages.send(online, MessageKey.MECHANISM_APPEAL_HINT, Arg.n("id", outcome.banId()));
        }

        if (online != null && mask != 0L && !(measure.blocksConnection() && !shadowed)) {
            behaviourEffects.apply(online, System.currentTimeMillis());
        }

        propagate(r, outcome, uuid);
    }

    /**
     * Rebuilds the behavioural state of an online subject after an amendment and asks the other instances to do the same. An amended sanction without a behavioural mask changes no in-session effect and is skipped.
     *
     * @param result the amendment outcome
     * @param now    the reference time in epoch milliseconds
     */
    public void reconcile(final AmendResult result, final long now) {
        if (result.behaviourMask() == 0L) {
            return;
        }
        final UUID uuid = UUID.fromString(result.uuid());
        network.publishBehaviourSync(uuid);
        final Player online = plugin.getServer().getPlayer(uuid);
        if (online == null) {
            return;
        }
        storage.activeBehaviours(uuid.toString(), now).whenComplete((rows, err) ->
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (err != null) {
                        log.error("amend", err, "behaviour reconcile failed for %s", online.getName());
                        return;
                    }
                    // The record is rebuilt from the remaining active rows rather than patched, so an expiry moved earlier by the amendment is honoured.
                    behaviourManager.remove(uuid);
                    for (final BehaviourRow row : rows) {
                        behaviourManager.apply(uuid, row.behaviourMask(), row.expiresAt(), row.reason());
                    }
                    behaviourEffects.reconcileConcealment(online, System.currentTimeMillis());
                }));
    }

    /**
     * Publishes the network directives a persisted sanction requires: a remote removal for a non-shadowed connection-blocking measure, and a behavioural reconciliation for any behavioural mask. A stayed, suspended, or warn-downgraded sanction applied no effect and propagates nothing; the bus of a standalone deployment absorbs both calls.
     */
    private void propagate(final ResolvedSanction r, final ExecutionOutcome outcome, final UUID uuid) {
        if (outcome.stayed() || outcome.suspended() || outcome.warned()) {
            return;
        }
        if (outcome.effectiveMeasure().blocksConnection() && !Behaviour.SHADOWED.in(outcome.behaviourMask())) {
            network.publishKick(uuid, r.reason() != null ? r.reason() : outcome.effectiveMeasure().name());
        }
        if (outcome.behaviourMask() != 0L) {
            network.publishBehaviourSync(uuid);
        }
    }

    /** Resolves the player-facing reason: the explicit reason when present, otherwise the measure's display name in the recipient's locale. */
    private String displayReason(final Player recipient, final ResolvedSanction r, final Measure measure) {
        if (r.reason() != null) {
            return r.reason();
        }
        return messages.plain(recipient, MessageKey.measureKey(measure));
    }

    private void kick(final Player online, final String reason) {
        final String tag = messages.localeTagFor(online);
        online.kick(messages.render(tag, MessageKey.MECHANISM_KICK, Arg.s("reason", reason)));
    }
}