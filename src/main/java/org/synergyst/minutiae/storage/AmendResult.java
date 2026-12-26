package org.synergyst.minutiae.storage;

import java.util.Objects;

/**
 * Outcome of an amend operation.
 *
 * <p>{@code diff} is the canonical summary persisted in the audit trail and is not meant for display; {@code changes} carries the same facts in structured form, from which a caller renders a localised report.
 *
 * @param found         whether the target sanction existed
 * @param diff          canonical summary of the fields that changed, as recorded in the audit trail
 * @param uuid          target player UUID string, or null when not found
 * @param measure       measure name, unaffected by amend
 * @param expiresAt     post-amend expiry timestamp, or zero for none
 * @param behaviourMask behavioural constraint mask, unaffected by amend
 * @param changes       the fields that changed, never null
 */
public record AmendResult(boolean found,
                          String diff,
                          String uuid,
                          String measure,
                          long expiresAt,
                          long behaviourMask,
                          Changes changes) {

    public AmendResult {
        Objects.requireNonNull(changes, "changes");
    }

    /**
     * The fields an amendment changed.
     *
     * @param ruleFrom    primary rule before the amendment, possibly null; meaningful only when {@code ruleTo} is non-null
     * @param ruleTo      primary rule after the amendment, or null when the rule did not change
     * @param reason      whether the reason changed
     * @param expiry      whether the expiry changed
     * @param expiresFrom expiry before the amendment in epoch milliseconds, or zero for none
     * @param expiresTo   expiry after the amendment in epoch milliseconds, or zero for none
     * @param provisions  number of cited provisions written in place of the earlier ones, or zero when they were left untouched
     * @param confirmed   whether the amendment confirmed a provisional hold
     * @param creditedMs  time spent under the sanction and counted toward the amended term, in milliseconds; zero when the expiry did not change
     */
    public record Changes(String ruleFrom, String ruleTo, boolean reason, boolean expiry,
                          long expiresFrom, long expiresTo, int provisions, boolean confirmed, long creditedMs) {

        /** The empty change set, carried by the result of an amendment whose target does not exist. */
        public static final Changes NONE = new Changes(null, null, false, false, 0L, 0L, 0, false, 0L);
    }
}