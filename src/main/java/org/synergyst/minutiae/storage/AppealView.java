package org.synergyst.minutiae.storage;

/**
 * Read projection of a single appeal.
 *
 * <p>{@code status} is one of {@code PENDING}, {@code ACCEPTED}, {@code DENIED}. {@code decidedAt} of zero denotes an appeal awaiting review; any other value is the epoch-millisecond decision timestamp, with {@code reviewer} naming the deciding staff member and {@code verdict} carrying the optional reason.
 *
 * @param id           appeal identifier
 * @param banId        appealed sanction identifier
 * @param appellant    name of the party that opened the case
 * @param text         statement of the party that opened the case
 * @param status       lifecycle status
 * @param verdict      decision reason, or null
 * @param reviewer     deciding staff name, or null
 * @param createdAt    submission timestamp
 * @param decidedAt    decision timestamp, or zero
 * @param action       stored code of the contested action
 * @param ground       stored code of the ground the case was opened on, as defined by {@link AppealGround}
 * @param subjectFiled whether the subject of the sanction is a party of the case; a case recorded without parties was opened by the subject
 */
public record AppealView(long id,
                         long banId,
                         String appellant,
                         String text,
                         String status,
                         String verdict,
                         String reviewer,
                         long createdAt,
                         long decidedAt,
                         String action,
                         String ground,
                         boolean subjectFiled) {
}