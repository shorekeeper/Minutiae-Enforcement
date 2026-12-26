package org.synergyst.minutiae.rank;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.synergyst.minutiae.lifecycle.LifecycleComponent;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.RankRow;
import org.synergyst.minutiae.storage.Storage;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The last rank each staff account was seen with.
 *
 * <p>A rank is resolved from live permissions and is therefore known only while its holder is connected. Comparing ranks with an account that has left needs the rank it was last seen with, which this cache keeps in memory and in storage. The cache is warmed from storage at boot.
 *
 * <p>An observation is taken when a player joins and when a player invokes one of the staff command roots. It is written only when it differs from the record held: a first sighting with a listed rank, a change of rank, or a change of name. An account that never held a listed rank is not staff and is not recorded; an account that held one and lost it is recorded with the default rank, since the stale rank would otherwise stand.
 *
 * <p>The backing map is concurrent and may be read from any thread. Observations inspect live permissions and are taken on the server main thread; the storage write is asynchronous.
 */
public final class RankCache implements LifecycleComponent, Listener {

    private static final int WARM_LIMIT = 10_000;

    /** Command roots whose use marks a sender as acting in a staff capacity. */
    private static final Set<String> STAFF_ROOTS = Set.of("enforce", "me-ban", "alam");

    /**
     * The last observation of one account.
     *
     * @param name the account name at that time
     * @param rank the rank identifier
     * @param ts   the observation timestamp in epoch milliseconds
     */
    public record Entry(String name, String rank, long ts) {
    }

    private final KernelLogger log;
    private final Storage storage;
    private final RankConfig ranks;
    private final ConcurrentHashMap<UUID, Entry> known = new ConcurrentHashMap<>(64);

    /**
     * Creates the cache.
     *
     * @param log     diagnostic logger
     * @param storage persistence backend
     * @param ranks   the rank catalogue observations are resolved against
     */
    public RankCache(final KernelLogger log, final Storage storage, final RankConfig ranks) {
        this.log = log;
        this.storage = storage;
        this.ranks = ranks;
    }

    @Override
    public String tag() {
        return "ranks";
    }

    @Override
    public void boot() {
        for (final RankRow row : storage.loadRanks(WARM_LIMIT).join()) {
            try {
                known.put(UUID.fromString(row.uuid()), new Entry(row.name(), row.rank(), row.ts()));
            } catch (final IllegalArgumentException malformed) {
                log.warn("ranks", "malformed persisted uuid '%s' skipped", row.uuid());
            }
        }
        log.info("ranks", "rank cache warmed with %d account(s)", known.size());
    }

    @Override
    public void shutdown() {
        known.clear();
    }

    /**
     * Returns the last observation of an account.
     *
     * @param uuid the account
     * @return the observation, or null when the account was never seen with a listed rank
     */
    public Entry lastKnown(final UUID uuid) {
        return uuid == null ? null : known.get(uuid);
    }

    /**
     * Reports whether an account was last seen with a listed rank. An account that lost its rank is recorded with the default one and is not staff.
     *
     * @param uuid the account, possibly null
     * @return {@code true} when the last observation holds a listed rank
     */
    public boolean isStaff(final UUID uuid) {
        final Entry seen = lastKnown(uuid);
        return seen != null && ranks.listed(seen.rank());
    }

    /**
     * Reports whether an account was last seen with a rank at or above a floor.
     *
     * @param uuid  the account, possibly null
     * @param floor the lowest rank that qualifies; an identifier that is not listed, the empty one included, admits every listed rank
     * @return {@code true} when the account is staff and its rank is the floor or senior to it
     */
    public boolean reaches(final UUID uuid, final String floor) {
        final Entry seen = lastKnown(uuid);
        if (seen == null || !ranks.listed(seen.rank())) {
            return false;
        }
        return !ranks.listed(floor) || ranks.standing(seen.rank()) >= ranks.standing(floor);
    }

    /**
     * Observes the rank a connected player holds. Must run on the server main thread.
     *
     * @param player the player
     */
    public void observe(final Player player) {
        observe(player.getUniqueId(), player.getName(), ranks.resolve(player), System.currentTimeMillis());
    }

    /**
     * Records an observation when it differs from the one held.
     *
     * @param uuid the account
     * @param name the account name
     * @param rank the resolved rank identifier
     * @param now  the observation timestamp in epoch milliseconds
     * @return a stage completing when the record is persisted; already complete when nothing is written
     */
    CompletableFuture<Void> observe(final UUID uuid, final String name, final String rank, final long now) {
        final Entry prior = known.get(uuid);
        final boolean unchanged = prior == null
                ? rank.equals(ranks.defaultId())
                : prior.rank().equals(rank) && prior.name().equals(name);
        if (unchanged) {
            return CompletableFuture.completedFuture(null);
        }
        known.put(uuid, new Entry(name, rank, now));
        return storage.saveRank(uuid.toString(), name, rank, now).exceptionally(err -> {
            log.warn("ranks", "rank record failed for %s: %s", name, err.getMessage());
            return null;
        });
    }

    /**
     * Observes the rank of a joining player.
     *
     * @param event the join event
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(final PlayerJoinEvent event) {
        observe(event.getPlayer());
    }

    /**
     * Observes the rank of a player who invokes a staff command, so a rank granted or withdrawn during a session is recorded without a rejoin.
     *
     * @param event the command event
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCommand(final PlayerCommandPreprocessEvent event) {
        if (STAFF_ROOTS.contains(rootOf(event.getMessage()))) {
            observe(event.getPlayer());
        }
    }

    /**
     * Extracts the command root of a command line: the leading token without its slash and without a namespace prefix, lowercased.
     *
     * @param message the command line as typed
     * @return the root
     */
    static String rootOf(final String message) {
        int start = message.startsWith("/") ? 1 : 0;
        int end = start;
        while (end < message.length() && !Character.isWhitespace(message.charAt(end))) {
            end++;
        }
        final int colon = message.lastIndexOf(':', end - 1);
        if (colon >= start) {
            start = colon + 1;
        }
        return message.substring(start, end).toLowerCase(Locale.ROOT);
    }
}