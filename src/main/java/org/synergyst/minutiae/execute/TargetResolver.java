package org.synergyst.minutiae.execute;

import com.destroystokyo.paper.profile.PlayerProfile;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.name.NameService;
import org.synergyst.minutiae.storage.Storage;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Resolves a target token of an issuance to an account without any blocking call on the server main thread.
 *
 * <p>The main-thread fast path consults the online set and the platform's offline-player cache. On a miss the resolution moves to the asynchronous scheduler, which queries the username history and, only as a last resort, the platform's authoritative resolver, whose remote lookup would otherwise stall the tick. On an offline-mode server a never-seen name still denotes exactly one account, derived from the name as presented.
 *
 * <p>The resolver holds no mutable state and is safe to invoke from any thread; the fast path is taken only on the primary thread.
 */
public final class TargetResolver {

    private final KernelLogger log;
    private final Storage storage;
    private final NameService names;
    private final JavaPlugin plugin;

    /**
     * Creates the resolver.
     *
     * @param log     diagnostic logger
     * @param storage persistence backend, for the username history
     * @param names   name resolver whose cache receives observed targets
     * @param plugin  owning plugin, for the online set and the platform resolver
     */
    public TargetResolver(final KernelLogger log, final Storage storage, final NameService names,
                          final JavaPlugin plugin) {
        this.log = log;
        this.storage = storage;
        this.names = names;
        this.plugin = plugin;
    }

    /**
     * Resolves a target token to an account.
     *
     * @param token the target token
     * @return a stage yielding the target, or null when no account resolves
     */
    public CompletableFuture<TargetRef> resolve(final String token) {
        if (plugin.getServer().isPrimaryThread()) {
            final Player online = plugin.getServer().getPlayerExact(token);
            if (online != null) {
                return CompletableFuture.completedFuture(new TargetRef(online.getUniqueId(), online.getName()));
            }
            final OfflinePlayer cached = plugin.getServer().getOfflinePlayerIfCached(token);
            if (cached != null) {
                return CompletableFuture.completedFuture(new TargetRef(cached.getUniqueId(),
                        cached.getName() != null ? cached.getName() : token));
            }
        }
        return storage.resolveUuidByName(token).thenApply(uuid -> {
            if (uuid != null) {
                try {
                    return new TargetRef(UUID.fromString(uuid), token);
                } catch (final IllegalArgumentException malformed) {
                    log.warn("enforce", "malformed persisted uuid '%s' for name '%s'", uuid, token);
                }
            }
            if (token.isEmpty() || token.length() > 16) {
                return null;
            }
            if (!plugin.getServer().getOnlineMode()) {
                // An offline-mode server derives every account identity from the name as presented, so a never-seen name still denotes exactly one account: the one that name would receive on first join.
                return new TargetRef(UUID.nameUUIDFromBytes(
                        ("OfflinePlayer:" + token).getBytes(StandardCharsets.UTF_8)), token);
            }
            // The authoritative resolver performs a remote lookup; this runs on a scheduler thread and therefore never stalls a tick. A name with no account yields an incomplete profile and is reported as unknown rather than fabricated into an account.
            final PlayerProfile profile = plugin.getServer().createProfile(token);
            if (!profile.complete(false) || profile.getId() == null) {
                return null;
            }
            return new TargetRef(profile.getId(), profile.getName() != null ? profile.getName() : token);
        });
    }

    /**
     * Records a resolved target as a name observation. The observation goes through the name resolver so that its cache holds the target at once; a storage-only write leaves the first display of the sanction showing the account identifier.
     *
     * @param target the resolved target
     */
    public void remember(final TargetRef target) {
        names.record(target.uuid(), target.name());
    }
}