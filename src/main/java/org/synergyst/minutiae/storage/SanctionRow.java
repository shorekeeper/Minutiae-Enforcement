package org.synergyst.minutiae.storage;

import java.util.Objects;

/**
 * Persistence projection of a sanction, mapping onto the {@code bans} table.
 *
 * <p>Timestamps are epoch milliseconds; a zero timestamp denotes the absence of the event it would record. The scalar components describe the sanction itself; {@link Windows} holds the deadlines of its deferrals and schedules, {@link Attribution} who it is credited to, and {@link Flags} its lifecycle switches.
 *
 * @param uuid          target player UUID as a string
 * @param subjectName   subject display name captured at issue time, or null
 * @param layout        originating layout key, or null for a manual sanction
 * @param rule          primary rule identifier, or null
 * @param reason        resolved reason text, or null
 * @param measure       measure name
 * @param issuedAt      issue timestamp, possibly backdated
 * @param expiresAt     expiry timestamp, or zero for none
 * @param annotations   serialised annotation display string
 * @param behaviourMask behavioural constraint mask
 * @param parentId      joinder parent sanction identifier, or zero
 * @param serverId      issuing server identifier, or null for standalone
 * @param windows       deadlines of deferrals and schedules
 * @param attribution   credit of the sanction
 * @param flags         lifecycle switches
 */
public record SanctionRow(String uuid,
                          String subjectName,
                          String layout,
                          String rule,
                          String reason,
                          String measure,
                          long issuedAt,
                          long expiresAt,
                          String annotations,
                          long behaviourMask,
                          long parentId,
                          String serverId,
                          Windows windows,
                          Attribution attribution,
                          Flags flags) {

    public SanctionRow {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(measure, "measure");
        Objects.requireNonNull(windows, "windows");
        Objects.requireNonNull(attribution, "attribution");
        Objects.requireNonNull(flags, "flags");
    }

    /**
     * Deadlines of the deferrals and schedules of a sanction, each zero when the sanction has none.
     *
     * @param stayUntil      time until which a stayed sanction may still be activated
     * @param decayAt        time at which the sanction leaves precedent
     * @param probationUntil end of the probation window the sanction opens
     * @param suspendUntil   end of the recidivism window of a suspended sentence
     * @param reviewAt       time of the scheduled staff review
     * @param expungeAt      time of removal from docket visibility
     * @param startsAt       time at which the term begins to run when it is appended to another term; zero for a term that runs from the issue time
     * @param cosignUntil    deadline of the second signature without which the sanction does not come into force; zero when none is demanded
     */
    public record Windows(long stayUntil, long decayAt, long probationUntil, long suspendUntil,
                          long reviewAt, long expungeAt, long startsAt, long cosignUntil) {

        /** The group of a sanction without any deadline. */
        public static final Windows NONE = new Windows(0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L);
    }

    /**
     * Credit of a sanction.
     *
     * @param staff    attribution shown to players and staff; may be overridden at issuance
     * @param issuedBy name of the sender that issued the sanction, never overridden; null or empty for a row recorded without one
     * @param link     external reference, or null
     */
    public record Attribution(String staff, String issuedBy, String link) {

        public Attribution {
            Objects.requireNonNull(staff, "staff");
        }
    }

    /**
     * Lifecycle switches of a sanction.
     *
     * @param active      whether the sanction is in force
     * @param stayed      whether activation is deferred by time
     * @param suspended   whether activation is deferred until recidivism
     * @param provisional whether the sanction is a holding action that precedes a decision
     * @param appealable  whether the sanction may be contested
     */
    public record Flags(boolean active, boolean stayed, boolean suspended, boolean provisional, boolean appealable) {
    }
}