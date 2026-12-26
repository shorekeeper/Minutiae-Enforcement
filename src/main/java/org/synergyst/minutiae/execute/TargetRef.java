package org.synergyst.minutiae.execute;

import java.util.Objects;
import java.util.UUID;

/**
 * A resolved sanction target: the account and the name it is displayed under.
 *
 * @param uuid the account identifier
 * @param name the display name; the token as typed when no stored name is known
 */
public record TargetRef(UUID uuid, String name) {

    public TargetRef {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(name, "name");
    }
}