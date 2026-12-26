package org.synergyst.minutiae.storage;

import java.util.List;
import java.util.Objects;

/**
 * The state of a sanction recorded before an amendment replaced it.
 *
 * <p>Every component is the value the sanction held when the amendment began. The record covers the fields an amendment can change together with the ones a change of measure touches, so that a later decision can return the sanction to this state field by field.
 *
 * @param id            revision identifier
 * @param banId         owning sanction identifier
 * @param ts            time of the amendment in epoch milliseconds
 * @param actor         name of the sender that made the amendment
 * @param rule          primary rule before the amendment, or null
 * @param reason        reason before the amendment, or null
 * @param expiresAt     expiry before the amendment in epoch milliseconds, or zero for none
 * @param provisions    cited provisions before the amendment, never null
 * @param provisional   whether the sanction was an unconfirmed holding action
 * @param creditedMs    credited time recorded with the decision trace before the amendment, in milliseconds
 * @param measure       measure name before the amendment
 * @param behaviourMask behavioural constraint mask before the amendment
 * @param active        whether the sanction was recorded as in force
 * @param startsAt      start of an appended term before the amendment, or zero
 */
public record RevisionRow(long id, long banId, long ts, String actor, String rule, String reason, long expiresAt,
                          List<String> provisions, boolean provisional, long creditedMs, String measure,
                          long behaviourMask, boolean active, long startsAt) {

    public RevisionRow {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(measure, "measure");
        provisions = List.copyOf(provisions);
    }
}