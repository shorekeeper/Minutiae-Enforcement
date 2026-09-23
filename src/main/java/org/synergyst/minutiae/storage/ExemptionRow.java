package org.synergyst.minutiae.storage;

/**
 * A recorded assertion that two accounts belong to distinct persons.
 *
 * <p>The pair is stored in canonical order, the lexically smaller UUID string
 * first, so that one row represents the unordered pair. An exempted pair is
 * never proposed as an evasion candidate in either direction.
 *
 * @param uuidA  the lexically smaller account UUID string
 * @param uuidB  the lexically larger account UUID string
 * @param author the staff name that recorded the assertion
 * @param ts     the record timestamp in epoch milliseconds
 */
public record ExemptionRow(String uuidA, String uuidB, String author, long ts) {
}