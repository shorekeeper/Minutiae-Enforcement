package org.synergyst.minutiae.engine;

import org.synergyst.minutiae.storage.ArmingRow;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runtime arming decisions layered over the configured arming posture.
 *
 * <p>An entry is an explicit decision for one automaton and takes precedence over configuration in both directions: an armed entry arms an automaton the configuration leaves in dry-run, and a disarmed entry holds an automaton in dry-run even under global arming. An automaton without an entry follows configuration.
 *
 * <p>Entries are read on every firing from event threads and written from command and storage threads; the backing map is concurrent.
 */
public final class ArmingOverlay {

    private final ConcurrentHashMap<String, Boolean> entries = new ConcurrentHashMap<>(8);

    /**
     * Returns the explicit decision for an automaton.
     *
     * @param automaton the automaton name
     * @return the decision, or null when the automaton follows configuration
     */
    public Boolean get(final String automaton) {
        return entries.get(automaton);
    }

    /**
     * Records an explicit decision for an automaton.
     *
     * @param automaton the automaton name
     * @param armed     whether the automaton is armed for live effect
     */
    public void set(final String automaton, final boolean armed) {
        entries.put(automaton, armed);
    }

    /**
     * Replaces the overlay with a persisted set of decisions.
     *
     * @param rows the persisted decisions
     */
    public void replace(final List<ArmingRow> rows) {
        final Map<String, Boolean> next = new HashMap<>(rows.size() * 2);
        for (final ArmingRow row : rows) {
            next.put(row.automaton(), row.armed());
        }
        // New decisions are written before stale ones are dropped, so an automaton present in both sets is never observed without its entry.
        entries.putAll(next);
        entries.keySet().retainAll(next.keySet());
    }
}