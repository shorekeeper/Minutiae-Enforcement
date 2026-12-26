package org.synergyst.minutiae.storage;

/**
 * The last rank a staff account was seen with.
 *
 * @param uuid the account UUID string
 * @param name the account name at the time of the observation
 * @param rank the rank identifier
 * @param ts   the observation timestamp in epoch milliseconds
 */
public record RankRow(String uuid, String name, String rank, long ts) {
}