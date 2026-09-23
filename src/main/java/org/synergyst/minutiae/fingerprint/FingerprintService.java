package org.synergyst.minutiae.fingerprint;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.synergyst.minutiae.engine.EventFacts;
import org.synergyst.minutiae.engine.EventKind;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.message.Arg;
import org.synergyst.minutiae.message.MessageKey;
import org.synergyst.minutiae.message.MessageService;
import org.synergyst.minutiae.storage.EvasionMatch;
import org.synergyst.minutiae.storage.Storage;

import java.net.InetAddress;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Coordinates fingerprint capture, evasion assessment, alerting, and the
 * hand-off of assessments to the automaton engine.
 *
 * <p>On login, when detection is enabled and the connection has not already
 * been refused by the access guard, the service builds a probe from the
 * incoming address and name, classifies the address, and composes an
 * asynchronous assessment against stored signals. The composition is joined on
 * the pre-login thread under a configured time bound: an assessment that
 * exceeds the bound is abandoned for that login and the connection proceeds
 * unscored, so a slow backend never stalls the login pipeline.
 *
 * <p>Every non-null assessment is published as an {@code EVASION} event to the
 * installed sink, irrespective of the alert threshold, so that automaton rules
 * decide on the score themselves. An assessment at or above the model's flag
 * threshold additionally raises a staff alert and is retained in a bounded
 * memory keyed by the connecting account, from which a subsequent adjudication
 * recovers the signal types that composed the flag.
 *
 * <p>For sanction issuance the service exposes {@link #capture(UUID)}, which
 * snapshots the target's session into weighted signal arrays for persistence.
 */
public final class FingerprintService implements Listener {

    private static final String ALERT_PERMISSION = "minutiae.fingerprint.alert";
    private static final int ALERT_MEMORY = 256;

    /**
     * The most recent alert raised against a connecting account.
     *
     * @param bannedUuid  the sanctioned account the probe best matched
     * @param score       the posterior probability of shared identity
     * @param agreedTypes the signal type codes whose agreement carried weight
     * @param at          the alert time in epoch milliseconds
     */
    public record Alert(String bannedUuid, double score, int[] agreedTypes, long at) {
    }

    private final KernelLogger log;
    private final Storage storage;
    private final SessionRegistry sessions;
    private final FingerprintConfig config;
    private final FingerprintEngine engine;
    private final MessageService messages;
    private final JavaPlugin plugin;

    // The sink is installed once the dispatch engine exists, which is after
    // this service is constructed; until then assessments are not published.
    private volatile Consumer<EventFacts> evasionSink = facts -> {
    };

    // Access-ordered so that eviction removes the least recently consulted
    // alert; every access is confined under the map's monitor.
    private final LinkedHashMap<UUID, Alert> alerts = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<UUID, Alert> eldest) {
            return size() > ALERT_MEMORY;
        }
    };

    public FingerprintService(final KernelLogger log,
                              final Storage storage,
                              final SessionRegistry sessions,
                              final FingerprintConfig config,
                              final FingerprintEngine engine,
                              final MessageService messages,
                              final JavaPlugin plugin) {
        this.log = log;
        this.storage = storage;
        this.sessions = sessions;
        this.config = config;
        this.engine = engine;
        this.messages = messages;
        this.plugin = plugin;
    }

    /**
     * Installs the receiver of published evasion events.
     *
     * @param sink the receiver; invoked on the pre-login thread
     */
    public void evasionSink(final Consumer<EventFacts> sink) {
        this.evasionSink = sink;
    }

    /**
     * Assesses an incoming login and raises an alert when the posterior
     * probability of shared identity reaches the model's flag threshold.
     *
     * @param event the pre-login event
     */
    @EventHandler(priority = EventPriority.NORMAL)
    public void onPreLogin(final AsyncPlayerPreLoginEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            return;
        }
        final InetAddress address = event.getAddress();
        final String name = event.getName();
        final UUID uuid = event.getUniqueId();
        final ProbeArrays probe = SignalCollector.probe(
                address, name, engine.networkClassifier(), engine.reverseDnsEnabled());
        final boolean datacenter = engine.networkClassifier().classify(address).datacenter();
        final long now = System.currentTimeMillis();

        final EvasionAssessment assessment;
        try {
            assessment = assess(probe, uuid, datacenter, now)
                    .get(config.assessTimeoutMs(), TimeUnit.MILLISECONDS);
        } catch (final TimeoutException e) {
            log.trace("fingerprint", "assessment of %s exceeded %d ms; login proceeds unscored",
                    name, config.assessTimeoutMs());
            return;
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        } catch (final ExecutionException e) {
            final Throwable cause = e.getCause() != null ? e.getCause() : e;
            log.error("fingerprint", cause, "assessment failed for %s; login proceeds unscored",
                    name);
            return;
        }
        if (assessment == null) {
            return;
        }

        final double probability = assessment.evidence().probability();
        evasionSink.accept(new EventFacts(EventKind.EVASION, uuid, name,
                Map.of("score", probability, "banned", assessment.uuid())));

        if (probability < engine.model().flagThreshold()) {
            return;
        }
        final int[] agreed = agreedTypes(assessment.evidence());
        synchronized (alerts) {
            alerts.put(uuid, new Alert(assessment.uuid(), probability, agreed, now));
        }
        raiseAlert(name, uuid, address,
                new EvasionMatch(assessment.uuid(), probability, agreed.length));
    }

    /**
     * Composes the asynchronous assessment of a probe.
     *
     * @param probe      the probe
     * @param subject    the connecting account
     * @param datacenter whether the probe address is a datacenter or proxy
     * @param now        the scoring time
     * @return a stage yielding the assessment, or null when no candidate exists
     */
    private CompletableFuture<EvasionAssessment> assess(final ProbeArrays probe, final UUID subject,
                                                        final boolean datacenter, final long now) {
        return storage.matchingSignals(probe.types(), probe.values(), now)
                .thenCompose(rows -> engine.assessLogin(rows, probe, subject, datacenter, now));
    }

    /**
     * Snapshots a player's recorded session into weighted signal arrays for
     * persistence with a sanction.
     *
     * @param uuid the target UUID
     * @return the capture arrays; empty when disabled or no session is recorded
     */
    public CaptureArrays capture(final UUID uuid) {
        if (!config.enabled()) {
            return new CaptureArrays(new int[0], new String[0], new double[0]);
        }
        final Session session = sessions.get(uuid);
        if (session == null) {
            log.trace("fingerprint", "no session for %s; capturing no signals", uuid);
            return new CaptureArrays(new int[0], new String[0], new double[0]);
        }
        // Capture runs on the asynchronous persist path, so the reverse-DNS
        // lookup carried by the extended capture is off the main thread.
        return SignalCollector.capture(session, config.weights(),
                engine.networkClassifier(), engine.reverseDnsEnabled());
    }

    /**
     * Scores an online player's current connection for diagnostic inspection.
     *
     * @param player the player to score
     * @return a stage yielding the best match, or null when none is found
     */
    public CompletableFuture<EvasionMatch> scorePlayer(final Player player) {
        final InetAddress address = player.getAddress() == null
                ? null : player.getAddress().getAddress();
        final ProbeArrays probe = SignalCollector.probe(
                address, player.getName(), engine.networkClassifier(), false);
        final boolean datacenter = engine.networkClassifier().classify(address).datacenter();
        final long now = System.currentTimeMillis();
        return assess(probe, player.getUniqueId(), datacenter, now).thenApply(a ->
                a == null ? null : new EvasionMatch(a.uuid(), a.evidence().probability(),
                        agreedTypes(a.evidence()).length));
    }

    /**
     * Returns the most recent alert raised against an account.
     *
     * @param uuid the account
     * @return the alert, or null when none is retained
     */
    public Alert lastAlert(final UUID uuid) {
        synchronized (alerts) {
            return alerts.get(uuid);
        }
    }

    /**
     * Discards the retained alert of an account after adjudication.
     *
     * @param uuid the account
     */
    public void clearAlert(final UUID uuid) {
        synchronized (alerts) {
            alerts.remove(uuid);
        }
    }

    /** Collects the type codes of agreements that carried non-zero weight. */
    private static int[] agreedTypes(final MatchEvidence evidence) {
        int n = 0;
        for (final EvidenceContribution c : evidence.contributions()) {
            if (c.agrees() && c.bits() != 0.0d) {
                n++;
            }
        }
        final int[] out = new int[n];
        int i = 0;
        for (final EvidenceContribution c : evidence.contributions()) {
            if (c.agrees() && c.bits() != 0.0d) {
                out[i++] = c.type();
            }
        }
        return out;
    }

    private void raiseAlert(final String name, final UUID uuid, final InetAddress address,
                            final EvasionMatch match) {
        log.warn("fingerprint", "EVASION ALERT: %s (%s, %s) score=%.2f matches banned=%s signals=%d",
                name, uuid, address == null ? "-" : address.getHostAddress(), match.score(),
                match.bannedUuid(), match.matchedSignals());

        final String score = String.format(Locale.ROOT, "%.2f", match.score());
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            for (final Player online : Bukkit.getOnlinePlayers()) {
                if (online.hasPermission(ALERT_PERMISSION)) {
                    messages.send(online, MessageKey.FINGERPRINT_ALERT,
                            Arg.s("name", name),
                            Arg.s("score", score),
                            Arg.s("banned", match.bannedUuid()));
                }
            }
        });
    }

    /** Returns the fingerprint engine. */
    public FingerprintEngine engine() {
        return engine;
    }

    /** Returns the active configuration. */
    public FingerprintConfig config() {
        return config;
    }

    /** Returns the session registry. */
    public SessionRegistry sessions() {
        return sessions;
    }
}