package org.synergyst.minutiae.storage.migration;

import java.util.List;

/**
 * A single forward-only schema revision.
 *
 * <p>Operations are declarative and idempotent, so a revision that fails partway
 * on a backend without transactional data definition is safely re-executed on
 * the next boot.
 *
 * @param version     strictly increasing revision number, starting at 1
 * @param description short human-readable summary for diagnostics
 * @param operations  ordered operations applied by the revision
 */
public record Migration(int version, String description, List<SchemaOp> operations) {

    public Migration {
        if (version < 1) {
            throw new IllegalArgumentException("migration version must be >= 1");
        }
        if (operations == null || operations.isEmpty()) {
            throw new IllegalArgumentException("migration must contain at least one operation");
        }
    }

    /**
     * Constructs a revision from a variadic operation list.
     *
     * @param version     revision number
     * @param description summary
     * @param operations  ordered operations
     * @return the revision
     */
    public static Migration of(final int version, final String description,
                               final SchemaOp... operations) {
        return new Migration(version, description, List.of(operations));
    }
}