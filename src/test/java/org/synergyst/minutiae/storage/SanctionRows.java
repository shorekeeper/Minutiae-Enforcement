package org.synergyst.minutiae.storage;

/**
 * Test factory of {@link SanctionRow} values. A draft starts from a plain active, appealable sanction under rule {@code P.2.1} issued at time 1000 by {@code mod}; a test states only the fields it is about.
 */
public final class SanctionRows {

    private SanctionRows() {
    }

    /**
     * Starts a draft.
     *
     * @param uuid    the subject UUID string
     * @param measure the measure name
     * @return the draft
     */
    public static Draft of(final String uuid, final String measure) {
        return new Draft(uuid, measure);
    }

    /** A mutable row under construction. */
    public static final class Draft {

        private final String uuid;
        private final String measure;
        private String rule = "P.2.1";
        private String staff = "mod";
        private String issuedBy = "mod";
        private long expiresAt;
        private long expungeAt;
        private long startsAt;
        private long cosignUntil;
        private boolean provisional;

        private Draft(final String uuid, final String measure) {
            this.uuid = uuid;
            this.measure = measure;
        }

        /** Sets the primary rule. */
        public Draft rule(final String value) {
            this.rule = value;
            return this;
        }

        /** Sets the attributed staff name. */
        public Draft staff(final String value) {
            this.staff = value;
            return this;
        }

        /** Sets the issuing sender name. */
        public Draft issuedBy(final String value) {
            this.issuedBy = value;
            return this;
        }

        /** Sets the expiry timestamp. */
        public Draft expiresAt(final long value) {
            this.expiresAt = value;
            return this;
        }

        /** Sets the docket-expungement timestamp. */
        public Draft expungeAt(final long value) {
            this.expungeAt = value;
            return this;
        }

        /** Sets the start of a term appended to another. */
        public Draft startsAt(final long value) {
            this.startsAt = value;
            return this;
        }

        /** Sets the deadline of a demanded second signature; such a row is recorded out of force. */
        public Draft cosignUntil(final long value) {
            this.cosignUntil = value;
            return this;
        }

        /** Marks the row as a provisional hold. */
        public Draft provisional() {
            this.provisional = true;
            return this;
        }

        /** Builds the row. */
        public SanctionRow build() {
            return new SanctionRow(uuid, "name", null, rule, "reason", measure, 1_000L, expiresAt, "", 0L, 0L, "",
                    new SanctionRow.Windows(0L, 0L, 0L, 0L, 0L, expungeAt, startsAt, cosignUntil),
                    new SanctionRow.Attribution(staff, issuedBy, null),
                    new SanctionRow.Flags(cosignUntil == 0L, false, false, provisional, true));
        }
    }
}