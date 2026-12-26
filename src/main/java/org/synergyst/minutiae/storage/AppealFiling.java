package org.synergyst.minutiae.storage;

import java.util.Objects;

/**
 * One claim filed against a sanction.
 *
 * @param banId  the contested sanction identifier
 * @param uuid   account of the filer as a UUID string; empty for a filer without an account
 * @param name   name of the filer
 * @param role   role the filer takes in the case
 * @param ground ground of the claim
 * @param text   statement of the claim
 * @param now    filing timestamp in epoch milliseconds
 */
public record AppealFiling(long banId, String uuid, String name, PartyRole role, AppealGround ground, String text,
                           long now) {

    public AppealFiling {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(ground, "ground");
        uuid = uuid == null ? "" : uuid;
        text = text == null ? "" : text;
    }
}