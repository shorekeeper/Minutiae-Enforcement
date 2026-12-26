package org.synergyst.minutiae.storage;

/**
 * One evidence record of a sanction.
 *
 * <p>A record is either on file or removed. A removed record is kept with the time of its removal and the sender that removed it; it satisfies no evidence demand and may be restored.
 *
 * @param id        record identifier
 * @param banId     owning sanction identifier
 * @param url       location of the evidence
 * @param type      operator-chosen label of the evidence kind, empty when none was given
 * @param addedBy   name of the sender that recorded the evidence
 * @param ts        record timestamp in epoch milliseconds
 * @param addedRank rank identifier the recording sender held at that time, empty for a record made without one
 * @param removedAt removal timestamp in epoch milliseconds, or zero for a record on file
 * @param removedBy name of the sender that removed the record, or null for a record on file
 */
public record EvidenceRow(long id, long banId, String url, String type, String addedBy, long ts, String addedRank,
                          long removedAt, String removedBy) {

    /**
     * Creates a record that is on file.
     *
     * @param id        record identifier
     * @param banId     owning sanction identifier
     * @param url       location of the evidence
     * @param type      label of the evidence kind, empty when none was given
     * @param addedBy   name of the sender that recorded the evidence
     * @param ts        record timestamp in epoch milliseconds
     * @param addedRank rank identifier the recording sender held at that time
     */
    public EvidenceRow(final long id, final long banId, final String url, final String type, final String addedBy,
                       final long ts, final String addedRank) {
        this(id, banId, url, type, addedBy, ts, addedRank, 0L, null);
    }

    /**
     * Reports whether the record is on file.
     *
     * @return {@code true} when the record carries no removal mark
     */
    public boolean onFile() {
        return removedAt == 0L;
    }
}