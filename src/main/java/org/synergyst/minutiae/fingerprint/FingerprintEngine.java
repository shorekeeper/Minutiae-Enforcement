package org.synergyst.minutiae.fingerprint;

import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.lifecycle.LifecycleComponent;
import org.synergyst.minutiae.lifecycle.Reloadable;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.BeliefRow;
import org.synergyst.minutiae.storage.ExemptionRow;
import org.synergyst.minutiae.storage.SessionIntervalRow;
import org.synergyst.minutiae.storage.Storage;
import org.synergyst.minutiae.web.hive.ClusterConfig;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Central coordinator of the Bayesian fingerprint model, its learned
 * reliability beliefs, the distinct-person exemptions, and the collaborators
 * that supply its inputs.
 *
 * <p>The engine holds a single published {@link EvidenceModel}, the
 * value-frequency oracle that estimates the non-match likelihood, the network
 * classifier that labels remote addresses, the session-correlation
 * configuration governing the behavioural adjustment, and the set of account
 * pairs adjudicated as distinct persons. It exposes login assessment, single
 * account assessment for diagnostic display, belief adjudication, and
 * exemption management.
 *
 * <h2>Observation construction</h2>
 *
 * <p>A candidate account's stored signals of the probe's types are folded into
 * one observation per probe type: an agreement when any stored value equals the
 * probe value, otherwise a disagreement against the most recently stored value
 * of that type. A type with no stored value yields no observation. The model
 * therefore sees both what matched and what contradicted, rather than
 * agreements alone.
 *
 * <h2>Exemptions</h2>
 *
 * <p>A pair adjudicated as distinct persons is held in memory as a canonical
 * pair key and is never proposed as a candidate in either direction. The set is
 * loaded at boot, refreshed alongside the frequency snapshot so that a pair
 * recorded by another instance sharing the backend takes effect within one
 * refresh period, and updated in place by this instance's own recordings.
 *
 * <h2>Threading</h2>
 *
 * <p>Assessment is asynchronous end to end: it composes storage stages and
 * never blocks the calling thread. Belief adjudication, exemption recording,
 * and snapshot rebuild dispatch their I/O to the asynchronous scheduler and
 * publish by wholesale reference assignment. The boot method is the only place
 * that joins storage on the calling thread.
 */
public final class FingerprintEngine implements LifecycleComponent, Reloadable {

    private static final int EXEMPT_LIMIT = 10_000;

    /** Struct-of-arrays view of one candidate's observations against a probe. */
    private record Observations(int count, int[] types, String[] values, boolean[] agrees,
                                long[] counts, long[] observedAt) {
    }

    private final KernelLogger log;
    private final Storage storage;
    private final AsyncScheduler scheduler;
    private final EvidenceConfig evidenceConfig;
    private final SessionCorrelationConfig correlationConfig;
    private final ClusterConfig clusterConfig;
    private final NetworkClassifier networkClassifier;
    private final boolean reverseDns;

    private final StorageFrequencyOracle oracle;
    private final SessionCorrelation correlation;

    // Both published references are replaced wholesale; a reader observes
    // either the previous or the next state in full.
    private volatile EvidenceModel model;
    private volatile Set<String> exemptPairs = Set.of();

    public FingerprintEngine(final KernelLogger log,
                             final Storage storage,
                             final AsyncScheduler scheduler,
                             final EvidenceConfig evidenceConfig,
                             final SessionCorrelationConfig correlationConfig,
                             final ClusterConfig clusterConfig,
                             final NetworkClassifier networkClassifier,
                             final boolean reverseDns) {
        this.log = log;
        this.storage = storage;
        this.scheduler = scheduler;
        this.evidenceConfig = evidenceConfig;
        this.correlationConfig = correlationConfig;
        this.clusterConfig = clusterConfig;
        this.networkClassifier = networkClassifier;
        this.reverseDns = reverseDns;
        this.oracle = new StorageFrequencyOracle(log, storage);
        this.correlation = new SessionCorrelation(correlationConfig);
    }

    @Override
    public String tag() {
        return "fingerprint-engine";
    }

    @Override
    public void boot() {
        final int loaded = rebuildModel();
        oracle.rebuild(System.currentTimeMillis());
        reloadExemptions();
        log.info("fingerprint", "engine online: prior=%.3f bits, flag>=%.2f, %d belief(s) loaded,"
                        + " %d exempt pair(s)",
                model.priorBits(), model.flagThreshold(), loaded, exemptPairs.size());
    }

    @Override
    public String reloadTag() {
        return "fingerprint-engine";
    }

    @Override
    public void reload() {
        rebuildModel();
        reloadExemptions();
        log.info("fingerprint", "engine model recompiled from persisted beliefs");
    }

    @Override
    public void shutdown() {
        // No owned resources beyond published references; nothing to release.
    }

    /**
     * Rebuilds the evidence model from the persisted belief table, using each
     * signal type's catalogue prior where no belief is stored.
     *
     * @return the number of persisted beliefs applied over their priors
     */
    private int rebuildModel() {
        final SignalType[] types = SignalType.values();
        final BetaBelief[] beliefs = new BetaBelief[types.length];
        for (int t = 0; t < types.length; t++) {
            beliefs[t] = types[t].reliabilityPrior();
        }
        int loaded = 0;
        for (final BeliefRow row : storage.loadBeliefs().join()) {
            if (row.type() >= 0 && row.type() < beliefs.length) {
                beliefs[row.type()] = new BetaBelief(row.alpha(), row.beta());
                loaded++;
            }
        }
        this.model = EvidenceModel.build(evidenceConfig, beliefs);
        return loaded;
    }

    /** Reloads the exemption set from storage, blocking the calling thread. */
    private void reloadExemptions() {
        final Set<String> pairs = new HashSet<>(64);
        for (final ExemptionRow row : storage.loadExemptions(EXEMPT_LIMIT).join()) {
            pairs.add(pairKey(row.uuidA(), row.uuidB()));
        }
        this.exemptPairs = Set.copyOf(pairs);
    }

    /**
     * Triggers an asynchronous rebuild of the frequency snapshot and the
     * exemption set.
     *
     * @param now the rebuild timestamp in epoch milliseconds
     */
    public void refreshFrequencies(final long now) {
        scheduler.run(() -> {
            oracle.rebuild(now);
            reloadExemptions();
        });
    }

    // ----------------------------------------------------------------------
    // Assessment
    // ----------------------------------------------------------------------

    /**
     * Assesses a connecting login against every candidate account.
     *
     * <p>The rows are the stored signals, of the probe's types, of every active
     * connection-blocking sanction whose account agrees with the probe on at
     * least one signal. They are grouped by account; the probe's own account
     * and every account exempted against it are excluded; each remaining
     * account is scored under the evidence model. The best candidate is then
     * correlated against the probe's temporal activity, the adjustment being
     * bounded by the correlation configuration. Any correlation failure
     * degrades to the unadjusted field-agreement score.
     *
     * @param rows         candidate stored signals
     * @param probe        the connection's probe
     * @param probeSubject the connecting account, or null when unknown
     * @param datacenter   whether the probe address is a datacenter or proxy
     * @param now          the scoring time in epoch milliseconds
     * @return a stage yielding the best candidate, or null when none exists
     */
    public CompletableFuture<EvasionAssessment> assessLogin(final List<MatchingSignalRow> rows,
                                                            final ProbeArrays probe,
                                                            final UUID probeSubject,
                                                            final boolean datacenter,
                                                            final long now) {
        final EvasionAssessment best = bestCandidate(rows, probe, probeSubject, datacenter, now);
        if (best == null || probeSubject == null) {
            return CompletableFuture.completedFuture(best);
        }
        return correlate(probeSubject.toString(), best.uuid(), now).thenApply(score ->
                score == CorrelationScore.NEUTRAL ? best
                        : new EvasionAssessment(best.uuid(), best.evidence().adjusted(score)));
    }

    /**
     * Assesses a single account's stored signals against a probe, retaining the
     * full per-observation decomposition for display.
     *
     * @param rows  stored signals of one account, of the probe's types
     * @param probe the probe
     * @param now   the scoring time in epoch milliseconds
     * @return the calibrated evidence with contributions populated
     */
    public MatchEvidence assessAccount(final List<MatchingSignalRow> rows, final ProbeArrays probe,
                                       final long now) {
        return score(observe(rows, probe), false, now);
    }

    private EvasionAssessment bestCandidate(final List<MatchingSignalRow> rows,
                                            final ProbeArrays probe, final UUID probeSubject,
                                            final boolean datacenter, final long now) {
        if (rows.isEmpty()) {
            return null;
        }
        final String self = probeSubject == null ? null : probeSubject.toString();
        // A sorted grouping makes tie-breaking between equal posteriors
        // deterministic across runs.
        final Map<String, List<MatchingSignalRow>> byAccount = new TreeMap<>();
        for (final MatchingSignalRow r : rows) {
            byAccount.computeIfAbsent(r.uuid(), k -> new ArrayList<>(8)).add(r);
        }
        EvasionAssessment best = null;
        for (final Map.Entry<String, List<MatchingSignalRow>> e : byAccount.entrySet()) {
            // Evasion is a different account; the account's own record and a pair
            // adjudicated distinct are not candidates.
            if (self != null && (self.equals(e.getKey()) || isExempt(self, e.getKey()))) {
                continue;
            }
            final Observations obs = observe(e.getValue(), probe);
            if (obs.count() == 0) {
                continue;
            }
            final MatchEvidence evidence = score(obs, datacenter, now);
            if (best == null || evidence.probability() > best.evidence().probability()) {
                best = new EvasionAssessment(e.getKey(), evidence);
            }
        }
        return best;
    }

    /**
     * Folds one account's stored signals into per-type observations against a
     * probe.
     *
     * @param stored the account's stored signals, of the probe's types
     * @param probe  the probe
     * @return the observations
     */
    private Observations observe(final List<MatchingSignalRow> stored, final ProbeArrays probe) {
        final int k = probe.size();
        final int[] types = new int[k];
        final String[] values = new String[k];
        final boolean[] agrees = new boolean[k];
        final long[] counts = new long[k];
        final long[] observed = new long[k];
        int n = 0;
        for (int i = 0; i < k; i++) {
            final int t = probe.types()[i];
            final String v = probe.values()[i];
            MatchingSignalRow agreeing = null;
            MatchingSignalRow latest = null;
            for (final MatchingSignalRow r : stored) {
                if (r.type() != t) {
                    continue;
                }
                if (r.value().equals(v) && (agreeing == null || r.observedAt() > agreeing.observedAt())) {
                    agreeing = r;
                }
                if (latest == null || r.observedAt() > latest.observedAt()) {
                    latest = r;
                }
            }
            if (latest == null) {
                continue;
            }
            types[n] = t;
            if (agreeing != null) {
                values[n] = v;
                agrees[n] = true;
                counts[n] = oracle.accountsBearing(t, v);
                observed[n] = agreeing.observedAt();
            } else {
                // The disagreement is measured against the most recent stored
                // value, whose frequency estimates the chance that two distinct
                // people would have agreed on it.
                values[n] = latest.value();
                agrees[n] = false;
                counts[n] = oracle.accountsBearing(t, latest.value());
                observed[n] = latest.observedAt();
            }
            n++;
        }
        return new Observations(n, types, values, agrees, counts, observed);
    }

    private MatchEvidence score(final Observations obs, final boolean datacenter, final long now) {
        return model.score(obs.count(), obs.types(), obs.values(), obs.agrees(), obs.counts(),
                obs.observedAt(), oracle.totalAccounts(), now, datacenter, true);
    }

    /**
     * Correlates the temporal activity of two accounts without blocking.
     *
     * @param probeUuid     the probe account UUID string
     * @param candidateUuid the candidate account UUID string
     * @param now           the reference time in epoch milliseconds
     * @return a stage yielding the correlation score, neutral on any failure or
     *         when either account has no recorded interval
     */
    private CompletableFuture<CorrelationScore> correlate(final String probeUuid,
                                                          final String candidateUuid,
                                                          final long now) {
        if (probeUuid.equals(candidateUuid)) {
            return CompletableFuture.completedFuture(CorrelationScore.NEUTRAL);
        }
        final int limit = correlationConfig.intervalLimit();
        final CompletableFuture<List<SessionIntervalRow>> a =
                storage.listSessionIntervals(probeUuid, limit);
        final CompletableFuture<List<SessionIntervalRow>> b =
                storage.listSessionIntervals(candidateUuid, limit);
        final CompletableFuture<long[]> ha = storage.hourHistogram(probeUuid);
        final CompletableFuture<long[]> hb = storage.hourHistogram(candidateUuid);
        // The joins below run only after every stage has completed, so they
        // return immediately and never park the thread.
        return CompletableFuture.allOf(a, b, ha, hb).thenApply(ignored -> {
            final List<SessionIntervalRow> ia = a.join();
            final List<SessionIntervalRow> ib = b.join();
            if (ia.isEmpty() || ib.isEmpty()) {
                return CorrelationScore.NEUTRAL;
            }
            return correlation.correlate(
                    loginsOf(ia), logoutsOf(ia), ipHashesOf(ia), ha.join(),
                    loginsOf(ib), logoutsOf(ib), ipHashesOf(ib), hb.join(), now);
        }).exceptionally(err -> {
            log.warn("fingerprint", "session correlation failed for %s vs %s: %s",
                    probeUuid, candidateUuid, err.getMessage());
            return CorrelationScore.NEUTRAL;
        });
    }

    private static long[] loginsOf(final List<SessionIntervalRow> rows) {
        final long[] out = new long[rows.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = rows.get(i).loginAt();
        }
        return out;
    }

    private static long[] logoutsOf(final List<SessionIntervalRow> rows) {
        final long[] out = new long[rows.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = rows.get(i).logoutAt();
        }
        return out;
    }

    private static long[] ipHashesOf(final List<SessionIntervalRow> rows) {
        final long[] out = new long[rows.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = SessionCorrelation.ipHash(rows.get(i).ip());
        }
        return out;
    }

    // ----------------------------------------------------------------------
    // Adjudication and exemptions
    // ----------------------------------------------------------------------

    /**
     * Updates the reliability beliefs of the signal types that composed a flag
     * according to a moderator's verdict, persists them, and rebuilds the model.
     *
     * @param types     the signal type codes that agreed in the flagged match
     * @param confirmed whether the moderator confirmed the flag as true evasion
     * @return a stage completing when the updated model is published
     */
    public CompletableFuture<Void> adjudicate(final int[] types, final boolean confirmed) {
        return scheduler.run(() -> {
            final long now = System.currentTimeMillis();
            final SignalType[] all = SignalType.values();
            final Map<Integer, BetaBelief> current = new HashMap<>();
            for (final BeliefRow row : storage.loadBeliefs().join()) {
                current.put(row.type(), new BetaBelief(row.alpha(), row.beta()));
            }
            for (final int t : types) {
                if (t < 0 || t >= all.length) {
                    continue;
                }
                final BetaBelief base = current.getOrDefault(t, all[t].reliabilityPrior());
                final BetaBelief updated = confirmed ? base.reinforce(1.0d) : base.penalize(1.0d);
                storage.saveBelief(t, updated.alpha(), updated.beta(), now).join();
            }
            rebuildModel();
            log.info("fingerprint", "adjudicated %d signal type(s) as %s",
                    types.length, confirmed ? "match" : "distinct");
        });
    }

    /**
     * Records that two accounts belong to distinct persons.
     *
     * @param uuidA  one account UUID string
     * @param uuidB  the other account UUID string
     * @param author the recording staff name
     * @param now    the record timestamp in epoch milliseconds
     * @return a stage completing when the exemption is persisted and in effect
     */
    public CompletableFuture<Void> exempt(final String uuidA, final String uuidB,
                                          final String author, final long now) {
        final String a = uuidA.compareTo(uuidB) <= 0 ? uuidA : uuidB;
        final String b = uuidA.compareTo(uuidB) <= 0 ? uuidB : uuidA;
        return storage.addExemption(a, b, author, now).thenRun(() -> {
            final Set<String> next = new HashSet<>(exemptPairs);
            next.add(pairKey(a, b));
            exemptPairs = Set.copyOf(next);
        });
    }

    /**
     * Removes a distinct-person record.
     *
     * @param uuidA one account UUID string
     * @param uuidB the other account UUID string
     * @return a stage yielding {@code true} when a record existed and was removed
     */
    public CompletableFuture<Boolean> unexempt(final String uuidA, final String uuidB) {
        final String a = uuidA.compareTo(uuidB) <= 0 ? uuidA : uuidB;
        final String b = uuidA.compareTo(uuidB) <= 0 ? uuidB : uuidA;
        return storage.removeExemption(a, b).thenApply(rows -> {
            final Set<String> next = new HashSet<>(exemptPairs);
            next.remove(pairKey(a, b));
            exemptPairs = Set.copyOf(next);
            return rows > 0;
        });
    }

    /**
     * Reports whether two accounts are recorded as distinct persons.
     *
     * @param uuidA one account UUID string
     * @param uuidB the other account UUID string
     * @return {@code true} when the pair is exempt
     */
    public boolean isExempt(final String uuidA, final String uuidB) {
        return exemptPairs.contains(pairKey(uuidA, uuidB));
    }

    private static String pairKey(final String uuidA, final String uuidB) {
        return uuidA.compareTo(uuidB) <= 0 ? uuidA + '|' + uuidB : uuidB + '|' + uuidA;
    }

    // ----------------------------------------------------------------------
    // Accessors
    // ----------------------------------------------------------------------

    /** Returns the published evidence model. */
    public EvidenceModel model() {
        return model;
    }

    /** Returns the frequency oracle. */
    public StorageFrequencyOracle oracle() {
        return oracle;
    }

    /** Returns the session-correlation computation. */
    public SessionCorrelation correlation() {
        return correlation;
    }

    /** Returns the session-correlation configuration. */
    public SessionCorrelationConfig correlationConfig() {
        return correlationConfig;
    }

    /** Returns the network classifier. */
    public NetworkClassifier networkClassifier() {
        return networkClassifier;
    }

    /** Returns the cluster configuration. */
    public ClusterConfig clusterConfig() {
        return clusterConfig;
    }

    /** Reports whether reverse-DNS derivation is enabled. */
    public boolean reverseDnsEnabled() {
        return reverseDns;
    }
}