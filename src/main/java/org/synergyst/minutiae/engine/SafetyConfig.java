package org.synergyst.minutiae.engine;

import org.bukkit.configuration.ConfigurationSection;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Safety configuration of the automatic-enforcement engine.
 *
 * <p>An automaton that is not armed is evaluated in forced dry-run: its plan resolves and reports but applies no effect. Arming is decided by the runtime overlay when it holds an explicit decision for the automaton, and by the configured posture otherwise. The throttle bounds the number of firings an automaton may perform per minute; a breach opens the automaton's breaker for {@code cooldownMs}, after which the breaker closes without operator intervention. A zero cooldown holds the breaker open until an explicit rearm. The system actor bounds what automation may do at all.
 *
 * <p>An armed automaton applies no effect to staff: a firing whose target holds the rank {@code immuneFrom} or a senior one is evaluated in dry-run and reported. A definition that watches a command staff use daily therefore cannot sanction the people who wrote it, while a compromised staff account is still reported.
 *
 * <p>Every component except the overlay is an immutable snapshot of the configuration section. The overlay is shared: a snapshot built from a section that was read again carries the overlay of the snapshot it succeeds, so runtime arming decisions are not lost with it.
 *
 * @param armedGlobally  whether every automaton is armed by configuration
 * @param armedAutomata  automaton names armed individually by configuration
 * @param throttlePerMin firings per minute permitted per automaton
 * @param cooldownMs     breaker cooldown in milliseconds, or zero to hold the breaker open until an explicit rearm
 * @param systemActor    the synthetic issuing authority
 * @param overlay        runtime arming decisions taking precedence over configuration
 * @param immuneFrom     identifier of the lowest rank automata spare; empty for every listed rank, null when staff are not spared
 */
public record SafetyConfig(boolean armedGlobally,
                           Set<String> armedAutomata,
                           int throttlePerMin,
                           long cooldownMs,
                           SystemActor systemActor,
                           ArmingOverlay overlay,
                           String immuneFrom) {

    /** Value of {@code immune-from} that switches the immunity off. */
    private static final String IMMUNITY_OFF = "none";

    /**
     * Creates a posture that spares every listed rank.
     *
     * @param armedGlobally  whether every automaton is armed by configuration
     * @param armedAutomata  automaton names armed individually by configuration
     * @param throttlePerMin firings per minute permitted per automaton
     * @param cooldownMs     breaker cooldown in milliseconds
     * @param systemActor    the synthetic issuing authority
     * @param overlay        runtime arming decisions
     */
    public SafetyConfig(final boolean armedGlobally, final Set<String> armedAutomata, final int throttlePerMin,
                        final long cooldownMs, final SystemActor systemActor, final ArmingOverlay overlay) {
        this(armedGlobally, armedAutomata, throttlePerMin, cooldownMs, systemActor, overlay, "");
    }

    /**
     * Materialises configuration from a section, applying fail-safe defaults. The overlay starts empty.
     *
     * @param section the {@code alam} section, or null
     * @return a configuration snapshot
     */
    public static SafetyConfig from(final ConfigurationSection section) {
        return from(section, new ArmingOverlay());
    }

    /**
     * Materialises configuration from a section over an existing overlay, applying fail-safe defaults.
     *
     * @param section the {@code alam} section, or null
     * @param overlay the runtime arming decisions the snapshot carries
     * @return a configuration snapshot
     */
    public static SafetyConfig from(final ConfigurationSection section, final ArmingOverlay overlay) {
        Objects.requireNonNull(overlay, "overlay");
        if (section == null) {
            return new SafetyConfig(false, Set.of(), 30, 300_000L,
                    new SystemActor("SYSTEM", Set.of(), false), overlay, "");
        }
        final boolean armedGlobally = section.getBoolean("armed", false);
        final Set<String> armed = new HashSet<>(section.getStringList("armed-automata"));
        final int throttle = Math.max(1, section.getInt("throttle.per-minute", 30));
        final long cooldownMs =
                Math.max(0L, section.getLong("throttle.cooldown-seconds", 300L)) * 1000L;

        final ConfigurationSection sys = section.getConfigurationSection("system");
        final String name = sys == null ? "SYSTEM" : sys.getString("name", "SYSTEM");
        final boolean allowAll = sys != null && sys.getBoolean("allow-all", false);
        final List<String> perms = sys == null ? List.of() : sys.getStringList("permissions");
        final SystemActor actor = new SystemActor(name, new HashSet<>(perms), allowAll);

        // An absent key spares every listed rank: the immunity is a safeguard and is in effect unless it is switched off by name.
        final String floor = section.getString("immune-from", "").trim();
        return new SafetyConfig(armedGlobally, armed, throttle, cooldownMs, actor, overlay,
                floor.equalsIgnoreCase(IMMUNITY_OFF) ? null : floor);
    }

    /**
     * Reports whether an automaton is armed for live effect.
     *
     * @param automaton the automaton name
     * @return {@code true} when armed
     */
    public boolean isArmed(final String automaton) {
        final Boolean runtime = overlay.get(automaton);
        return runtime != null ? runtime : armedGlobally || armedAutomata.contains(automaton);
    }
}