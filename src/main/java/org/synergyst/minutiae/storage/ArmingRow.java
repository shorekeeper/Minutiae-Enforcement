package org.synergyst.minutiae.storage;

/**
 * A persisted runtime arming decision for one automaton.
 *
 * @param automaton the automaton name
 * @param armed     whether the automaton is armed for live effect
 * @param actor     the staff name that recorded the decision
 * @param ts        the record timestamp in epoch milliseconds
 */
public record ArmingRow(String automaton, boolean armed, String actor, long ts) {
}