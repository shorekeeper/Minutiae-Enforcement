package org.synergyst.minutiae.execute;

import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.synergyst.minutiae.behaviour.Behaviour;
import org.synergyst.minutiae.lifecycle.LifecycleComponent;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.message.Arg;
import org.synergyst.minutiae.message.MessageKey;
import org.synergyst.minutiae.message.MessageService;
import org.synergyst.minutiae.name.NameService;
import org.synergyst.minutiae.net.NetworkBus;
import org.synergyst.minutiae.notify.NotificationService;
import org.synergyst.minutiae.storage.SanctionState;
import org.synergyst.minutiae.storage.SanctionView;
import org.synergyst.minutiae.storage.Storage;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * The second signature: brings a sanction that awaits one into force, and vacates the ones nobody signed in time.
 *
 * <p>A sanction that demands a second signature is recorded at issuance and imposes nothing. A staff member other than its issuer signs it within the configured window; the signature is a guarded storage update, so of two concurrent signers exactly one succeeds, and the issuer is refused both here and by the update itself. On signing, the sanction comes into force through the same effect routine a reinstatement uses. A sanction whose own deferral (a stay, a suspended sentence) is still pending stays deferred: the signature removes the demand, not the deferral.
 *
 * <p>The term of a signed sanction runs from its issue time, so the time spent awaiting the signature counts toward it.
 *
 * <p>A poller claims sanctions whose window has passed, vacates them under the system actor's name, and notifies staff. Vacating keeps an unsigned sanction out of precedent, as it never took effect. The poll runs off the main thread; every reply and entity-touching action is marshalled to it.
 */
public final class CosignService implements LifecycleComponent {

    private static final long POLL_TICKS = 20L * 60L;
    private static final int CLAIM_LIMIT = 16;

    private final KernelLogger log;
    private final JavaPlugin plugin;
    private final Storage storage;
    private final MessageService messages;
    private final NotificationService notifications;
    private final SanctionLift lift;
    private final NetworkBus network;
    private final NameService names;
    private final Supplier<String> lapseActor;

    private BukkitTask task;

    /**
     * Creates the service.
     *
     * @param log           diagnostic logger
     * @param plugin        owning plugin, for scheduling
     * @param storage       persistence backend
     * @param messages      localisation service
     * @param notifications staff notification service
     * @param lift          lift path, whose effect routine brings a signed sanction into force
     * @param network       directive publication surface
     * @param names         account-name resolver
     * @param lapseActor    supplies the name recorded as the actor that vacates unsigned sanctions; a blank name selects the technical name 'system'
     */
    public CosignService(final KernelLogger log,
                         final JavaPlugin plugin,
                         final Storage storage,
                         final MessageService messages,
                         final NotificationService notifications,
                         final SanctionLift lift,
                         final NetworkBus network,
                         final NameService names,
                         final Supplier<String> lapseActor) {
        this.log = log;
        this.plugin = plugin;
        this.storage = storage;
        this.messages = messages;
        this.notifications = notifications;
        this.lift = lift;
        this.network = network;
        this.names = names;
        this.lapseActor = lapseActor;
    }

    @Override
    public String tag() {
        return "cosign";
    }

    @Override
    public void boot() {
        this.task = plugin.getServer().getScheduler()
                .runTaskTimerAsynchronously(plugin, this::poll, POLL_TICKS, POLL_TICKS);
        log.info("cosign", "lapse poller scheduled every %d tick(s)", POLL_TICKS);
    }

    @Override
    public void shutdown() {
        if (task != null) {
            task.cancel();
        }
    }

    /**
     * Gives the second signature to a sanction on behalf of a sender. The outcome is reported to the sender: not found, not awaiting a signature, refused to the issuer, or signed.
     *
     * @param actor the signing sender
     * @param id    the sanction identifier
     */
    public void sign(final CommandSender actor, final long id) {
        final String signer = actor.getName();
        final long now = System.currentTimeMillis();
        storage.findSanction(id).thenCompose(view -> {
            if (view == null) {
                runMain(() -> messages.send(actor, MessageKey.LIFT_NOT_FOUND, Arg.n("id", id)));
                return done();
            }
            if (SanctionState.of(view, now) != SanctionState.UNSIGNED) {
                runMain(() -> messages.send(actor, MessageKey.COSIGN_NOT_DUE, Arg.n("id", id)));
                return done();
            }
            // Two signatures mean two people: the sender that issued the sanction cannot supply the second one, whatever name the sanction is attributed to.
            if (view.issuer().equals(signer)) {
                runMain(() -> messages.send(actor, MessageKey.COSIGN_OWN, Arg.n("id", id)));
                return done();
            }
            return storage.cosignSanction(id, signer, now)
                    .thenAccept(rows -> runMain(() -> conclude(actor, view, rows, now)));
        }).exceptionally(err -> {
            log.error("cosign", err, "second signature failed for sanction #%d", id);
            runMain(() -> messages.send(actor, MessageKey.ERROR_ENFORCE_FAILED, Arg.s("error", rootMessage(err))));
            return null;
        });
    }

    /** Applies the consequences of a signature. Runs on the server main thread. */
    private void conclude(final CommandSender actor, final SanctionView view, final int rows, final long now) {
        // Zero rows means the window passed, another signer won, or the sanction was lifted between the read and the write.
        if (rows == 0) {
            messages.send(actor, MessageKey.COSIGN_NOT_DUE, Arg.n("id", view.id()));
            return;
        }
        if (view.stayed() == 0 && view.suspended() == 0) {
            lift.bringIntoForce(view, now);
            propagate(view);
        }
        final String target = nameOf(view.uuid());
        messages.send(actor, MessageKey.COSIGN_DONE,
                Arg.n("id", view.id()), Arg.s("target", target), Arg.measure(view.measure()));
        notifications.dispatch(List.of(), MessageKey.NOTIFY_COSIGN,
                Arg.n("id", view.id()), Arg.s("target", target), Arg.measure(view.measure()),
                Arg.s("issuer", view.issuer()), Arg.s("staff", actor.getName()));
        log.info("cosign", "#%d signed by %s (issued by %s)", view.id(), actor.getName(), view.issuer());
    }

    /** Publishes the directives the other instances need once the sanction is in force. */
    private void propagate(final SanctionView view) {
        final UUID uuid;
        try {
            uuid = UUID.fromString(view.uuid());
        } catch (final IllegalArgumentException malformed) {
            return;
        }
        if (blocksConnection(view.measure()) && !Behaviour.SHADOWED.in(view.behaviourMask())) {
            // The directive carries the canonical raw fallback; the receiving instance renders the screen per recipient.
            network.publishKick(uuid, view.reason() != null ? view.reason() : view.measure());
        }
        if (view.behaviourMask() != 0L) {
            network.publishBehaviourSync(uuid);
        }
    }

    private void poll() {
        final List<SanctionView> lapsed;
        try {
            // The name is read per poll, so a reload of the system actor reaches the next lapse.
            final String configured = lapseActor.get();
            lapsed = storage.claimUnsigned(System.currentTimeMillis(),
                    configured == null || configured.isBlank() ? "system" : configured, CLAIM_LIMIT).join();
        } catch (final RuntimeException e) {
            log.warn("cosign", "lapse poll failed: %s", e.getMessage());
            return;
        }
        for (final SanctionView v : lapsed) {
            notifications.dispatch(List.of(), MessageKey.NOTIFY_COSIGN_LAPSED,
                    Arg.n("id", v.id()), Arg.measure(v.measure()), Arg.s("staff", v.issuer()));
            log.info("cosign", "sanction #%d vacated: no second signature", v.id());
        }
    }

    private static boolean blocksConnection(final String measureName) {
        try {
            return Measure.parse(measureName).blocksConnection();
        } catch (final IllegalArgumentException unknown) {
            return false;
        }
    }

    private String nameOf(final String uuid) {
        try {
            return names.name(UUID.fromString(uuid));
        } catch (final IllegalArgumentException malformed) {
            return uuid;
        }
    }

    private static CompletableFuture<Void> done() {
        return CompletableFuture.completedFuture(null);
    }

    private void runMain(final Runnable task) {
        plugin.getServer().getScheduler().runTask(plugin, task);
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