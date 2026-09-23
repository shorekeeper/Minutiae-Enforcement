package org.synergyst.minutiae.web;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Failed-authentication counter and lockout, keyed by client address.
 *
 * <p>The token comparison itself is constant-time, which denies a timing side
 * channel over the token space but places no bound on the number of guesses. The
 * guard supplies that bound: a client that accumulates {@code maxAttempts}
 * failures within {@code windowMillis} is refused for {@code lockoutMillis},
 * irrespective of the tokens presented.
 *
 * <p>Attempts are held in a per-address fixed-capacity ring of failure
 * timestamps sized to the attempt threshold, so the state per address is a small
 * primitive array. A successful authentication clears the address outright.
 *
 * <p>Entries are reclaimed by an amortised sweep triggered from the record path
 * on a lock-free counter. The backing map is concurrent and each ring guards its
 * own state; requests arrive from the transport pool concurrently.
 */
public final class LoginGuard {

    private static final int SWEEP_EVERY = 256;

    private final class Attempts {

        private final long[] stamps;
        private int count;
        private int head;
        private long lockedUntil;

        Attempts() {
            this.stamps = new long[maxAttempts];
        }

        /**
         * Records a failure and reports whether the lockout is now in effect.
         *
         * @param now the failure time
         * @return {@code true} when the address is locked out
         */
        synchronized boolean fail(final long now) {
            stamps[head] = now;
            head = (head + 1) % stamps.length;
            if (count < stamps.length) {
                count++;
            }
            if (count < maxAttempts) {
                return false;
            }
            // The window is measured against the oldest retained failure: the
            // ring holds exactly the threshold, so a full ring within the window
            // is precisely the lockout condition.
            final int oldest = (head - count + stamps.length * 2) % stamps.length;
            if (now - stamps[oldest] <= windowMillis) {
                lockedUntil = now + lockoutMillis;
                count = 0;
                head = 0;
                return true;
            }
            return false;
        }

        synchronized boolean locked(final long now) {
            return lockedUntil > now;
        }

        synchronized long lockedUntil() {
            return lockedUntil;
        }

        synchronized boolean idle(final long horizon) {
            return lockedUntil < horizon && (count == 0 || newest() < horizon);
        }

        private long newest() {
            return count == 0 ? 0L : stamps[(head - 1 + stamps.length) % stamps.length];
        }
    }

    private final int maxAttempts;
    private final long windowMillis;
    private final long lockoutMillis;
    private final Map<String, Attempts> byAddress = new ConcurrentHashMap<>(64);
    private final AtomicInteger ops = new AtomicInteger();

    /**
     * Creates the guard.
     *
     * @param maxAttempts   failures tolerated within the window
     * @param windowMillis  attempt-counting window
     * @param lockoutMillis refusal duration once the threshold is reached
     */
    public LoginGuard(final int maxAttempts, final long windowMillis, final long lockoutMillis) {
        this.maxAttempts = Math.max(1, maxAttempts);
        this.windowMillis = Math.max(1_000L, windowMillis);
        this.lockoutMillis = Math.max(1_000L, lockoutMillis);
    }

    /**
     * Reports whether an address is currently refused.
     *
     * @param address the client address
     * @param now     the reference time
     * @return {@code true} when the address is locked out
     */
    public boolean locked(final String address, final long now) {
        final Attempts a = byAddress.get(address);
        return a != null && a.locked(now);
    }

    /**
     * Returns the remaining lockout of an address in seconds.
     *
     * @param address the client address
     * @param now     the reference time
     * @return the remaining seconds, or zero when not locked out
     */
    public long remainingSeconds(final String address, final long now) {
        final Attempts a = byAddress.get(address);
        if (a == null) {
            return 0L;
        }
        final long until = a.lockedUntil();
        return until <= now ? 0L : (until - now + 999L) / 1000L;
    }

    /**
     * Records a failed authentication.
     *
     * @param address the client address
     * @param now     the failure time
     * @return {@code true} when the failure triggered the lockout
     */
    public boolean fail(final String address, final long now) {
        sweep(now);
        return byAddress.computeIfAbsent(address, k -> new Attempts()).fail(now);
    }

    /**
     * Clears the failure history of an address after a successful
     * authentication.
     *
     * @param address the client address
     */
    public void succeed(final String address) {
        byAddress.remove(address);
    }

    private void sweep(final long now) {
        if (ops.incrementAndGet() % SWEEP_EVERY != 0) {
            return;
        }
        final long horizon = now - Math.max(windowMillis, lockoutMillis);
        final Iterator<Map.Entry<String, Attempts>> it = byAddress.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().idle(horizon)) {
                it.remove();
            }
        }
    }
}