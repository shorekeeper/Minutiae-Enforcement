package org.synergyst.minutiae.execute;

import org.bukkit.command.CommandSender;
import org.synergyst.minutiae.storage.SanctionView;

/**
 * The operations of the lift path that a decision over a sanction depends on.
 *
 * <p>A decision path consults the target-dependent gates before it persists anything, and lifts the sanction once its own record is written. Depending on this contract rather than on {@link SanctionLift} keeps such a path free of platform references, so it runs against a recording implementation outside a server.
 */
public interface LiftPath {

    /**
     * Enforces the gates that depend on the loaded sanction. A failing gate reports its refusal to the actor.
     *
     * @param actor the lifting sender
     * @param view  the loaded sanction
     * @return {@code true} when every gate passes
     */
    boolean gate(CommandSender actor, SanctionView view);

    /**
     * Lifts a sanction under a kind with a plain reason and no modifiers. The outcome is reported to the actor.
     *
     * @param actor  the lifting sender
     * @param id     the sanction identifier
     * @param kind   the lift kind
     * @param reason the lift reason, or null
     */
    void lift(CommandSender actor, long id, LiftKind kind, String reason);
}