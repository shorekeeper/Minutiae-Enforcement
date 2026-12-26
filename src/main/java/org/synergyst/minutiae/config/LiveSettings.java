package org.synergyst.minutiae.config;

import org.bukkit.configuration.ConfigurationSection;
import org.synergyst.minutiae.engine.ArmingOverlay;
import org.synergyst.minutiae.engine.ProofStandards;
import org.synergyst.minutiae.engine.SafetyConfig;
import org.synergyst.minutiae.execute.AppealConfig;
import org.synergyst.minutiae.execute.BroadcastConfig;
import org.synergyst.minutiae.execute.CosignConfig;
import org.synergyst.minutiae.execute.EscalationConfig;
import org.synergyst.minutiae.lifecycle.Reloadable;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.time.DurationSpec;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Reloadable holder of the policy sections of the configuration: {@code alam}, {@code standards}, {@code appeals}, {@code provisional}, {@code double-jeopardy}, {@code cosign}, {@code escalation}, and {@code broadcast}.
 *
 * <p>The sections are parsed into one immutable snapshot published through a single volatile field. A reader calls an accessor at the moment of use and does not keep the result across operations, so a reload reaches every reader without rebuilding it. A reader that consults several values of one section within one operation takes the section object once and reads from that.
 *
 * <p>A reload parses every section before it publishes anything, so a section that fails to parse leaves the earlier snapshot in effect as a whole.
 *
 * <p>The arming overlay is owned by the holder and carried into every snapshot of the safety posture: a runtime arming decision outlives a reload of the {@code alam} section. Breaker state and throttle history live in the dispatch engine and are untouched by a reload.
 *
 * <p>The holder is safe for concurrent read from any thread; a reload runs on the server main thread.
 */
public final class LiveSettings implements Reloadable {

    private static final long DEFAULT_PROVISIONAL_MAX_MS = 86_400_000L;
    private static final long DEFAULT_REPEAT_WINDOW_MS = 600_000L;

    /** One parse of every policy section. */
    private record Snapshot(SafetyConfig safety, ProofStandards standards, AppealConfig appeals, CosignConfig cosign,
                            EscalationConfig escalation, BroadcastConfig broadcast,
                            long provisionalMaxMs, long repeatWindowMs) {
    }

    private final KernelLogger log;
    private final Supplier<ConfigurationSection> source;
    private final ArmingOverlay overlay = new ArmingOverlay();

    private volatile Snapshot current;

    /**
     * Creates the holder and parses the sections once.
     *
     * @param log    diagnostic logger
     * @param source supplies the configuration root; consulted at construction and on every reload, so it must yield the root as it stands after the file is read again
     */
    public LiveSettings(final KernelLogger log, final Supplier<ConfigurationSection> source) {
        this.log = Objects.requireNonNull(log, "log");
        this.source = Objects.requireNonNull(source, "source");
        this.current = read();
    }

    @Override
    public String reloadTag() {
        return "settings";
    }

    @Override
    public void reload() {
        this.current = read();
        log.info("config", "policy sections reloaded");
    }

    /** Returns the safety posture of the automaton engine. Every snapshot carries the same arming overlay. */
    public SafetyConfig safety() {
        return current.safety();
    }

    /** Returns the standards of proof. */
    public ProofStandards standards() {
        return current.standards();
    }

    /** Returns the limits on contesting a sanction. */
    public AppealConfig appeals() {
        return current.appeals();
    }

    /** Returns the policy of the second signature. */
    public CosignConfig cosign() {
        return current.cosign();
    }

    /** Returns the escalation policy. */
    public EscalationConfig escalation() {
        return current.escalation();
    }

    /** Returns the public announcement policy. */
    public BroadcastConfig broadcast() {
        return current.broadcast();
    }

    /**
     * Returns the cap applied to a provisional hold.
     *
     * @return the cap in milliseconds, or zero for none
     */
    public long provisionalMaxMs() {
        return current.provisionalMaxMs();
    }

    /**
     * Returns the span within which a second sanction of one subject under one rule is refused.
     *
     * @return the span in milliseconds, or zero for none
     */
    public long repeatWindowMs() {
        return current.repeatWindowMs();
    }

    private Snapshot read() {
        final ConfigurationSection root = source.get();
        return new Snapshot(
                SafetyConfig.from(root.getConfigurationSection("alam"), overlay),
                ProofStandards.from(root.getConfigurationSection("standards"), log),
                AppealConfig.from(root.getConfigurationSection("appeals"), log),
                CosignConfig.from(root.getConfigurationSection("cosign"), log),
                EscalationConfig.from(root.getConfigurationSection("escalation")),
                BroadcastConfig.from(root.getConfigurationSection("broadcast")),
                provisionalMax(root),
                repeatWindow(root));
    }

    /** Reads the provisional-hold cap. The permanent duration disables the cap and yields zero; a value that is not a duration falls back to 24 hours. */
    private long provisionalMax(final ConfigurationSection root) {
        final String raw = root.getString("provisional.max", "24h");
        try {
            final DurationSpec cap = DurationSpec.parse(raw);
            return cap.permanent() ? 0L : cap.millis();
        } catch (final IllegalArgumentException e) {
            log.warn("config", "provisional.max '%s' is not a duration (%s); using 24h", raw, e.getMessage());
            return DEFAULT_PROVISIONAL_MAX_MS;
        }
    }

    /** Reads the repeat window. A zero span disables the refusal; a value that is not a finite duration falls back to 10 minutes. */
    private long repeatWindow(final ConfigurationSection root) {
        final String raw = root.getString("double-jeopardy.window", "10m");
        try {
            final DurationSpec window = DurationSpec.parse(raw);
            if (!window.permanent()) {
                return window.millis();
            }
            log.warn("config", "double-jeopardy.window cannot be permanent; using 10m");
        } catch (final IllegalArgumentException e) {
            log.warn("config", "double-jeopardy.window '%s' is not a duration (%s); using 10m", raw, e.getMessage());
        }
        return DEFAULT_REPEAT_WINDOW_MS;
    }
}