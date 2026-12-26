package org.synergyst.minutiae.storage;

/**
 * Read projection of a single sanction, sufficient to display it and to reconcile its effects when lifted or amended.
 *
 * <p>{@code liftedAt} of zero denotes a sanction that has not been lifted. {@code parentId} of zero denotes a sanction that is not woven under a parent. {@code startsAt} of zero denotes a term that runs from the issue time. {@code cosignUntil} of zero denotes a sanction that awaits no second signature, either because none was demanded or because it was given.
 *
 * @param id            sanction identifier
 * @param uuid          target player UUID as a string
 * @param layout        originating layout key, or null
 * @param rule          primary rule identifier, or null
 * @param reason        resolved reason text, or null
 * @param issuedAt      issue timestamp
 * @param expiresAt     expiry timestamp, or zero
 * @param staff         attributed staff name
 * @param measure       measure name
 * @param active        active flag
 * @param stayed        stay flag
 * @param suspended     suspended-sentence flag
 * @param behaviourMask behavioural constraint mask
 * @param liftedAt      lift timestamp, or zero
 * @param liftedBy      lifting actor, or null
 * @param appealable    appealability flag
 * @param parentId      joinder parent sanction identifier, or zero
 * @param liftKind      lift kind code as defined by {@code LiftKind}; zero (vacate) for unlifted rows and for lifts recorded without a kind
 * @param issuedBy      name of the sender that issued the sanction; empty for a row recorded without one
 * @param startsAt      time at which a term appended to another begins to run, or zero
 * @param cosignUntil   deadline of the second signature the sanction awaits, or zero
 * @param cosignBy      name of the sender that gave the second signature, or null
 * @param provisional   provisional-hold flag: one for a holding action that no amendment has confirmed
 */
public record SanctionView(long id,
                           String uuid,
                           String layout,
                           String rule,
                           String reason,
                           long issuedAt,
                           long expiresAt,
                           String staff,
                           String measure,
                           int active,
                           int stayed,
                           int suspended,
                           long behaviourMask,
                           long liftedAt,
                           String liftedBy,
                           int appealable,
                           long parentId,
                           int liftKind,
                           String issuedBy,
                           long startsAt,
                           long cosignUntil,
                           String cosignBy,
                           int provisional) {

    /**
     * Returns the name of the sender that issued the sanction. A row recorded without an issuer falls back to the attributed staff name, the closest fact such a row holds.
     *
     * @return the issuer name
     */
    public String issuer() {
        return issuedBy == null || issuedBy.isEmpty() ? staff : issuedBy;
    }

    /**
     * Returns the time from which the term of the sanction runs: the start of an appended term, otherwise the issue time.
     *
     * @return the term origin in epoch milliseconds
     */
    public long termStart() {
        return startsAt != 0L ? startsAt : issuedAt;
    }
}