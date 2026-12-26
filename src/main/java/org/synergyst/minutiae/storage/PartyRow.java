package org.synergyst.minutiae.storage;

/**
 * One party of an appeal.
 *
 * @param appealId identifier of the case
 * @param uuid     account of the party as a UUID string; empty for a party without an account
 * @param name     name of the party
 * @param role     stored code of the role, as defined by {@link PartyRole}
 * @param ground   stored code of the ground of the claim, as defined by {@link AppealGround}
 * @param claim    state of the claim: {@code OPEN} until the case is decided, {@code CLOSED} afterwards
 * @param text     statement of the claim
 * @param ts       time the party entered the case, in epoch milliseconds
 */
public record PartyRow(long appealId, String uuid, String name, String role, String ground, String claim,
                       String text, long ts) {
}