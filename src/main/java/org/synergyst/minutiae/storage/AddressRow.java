package org.synergyst.minutiae.storage;

/**
 * A recorded address observation for an account.
 *
 * @param ip        the remote address string
 * @param firstSeen first observation in epoch milliseconds
 * @param lastSeen  most recent observation in epoch milliseconds
 * @param hits      number of observations
 */
public record AddressRow(String ip, long firstSeen, long lastSeen, long hits) {
}