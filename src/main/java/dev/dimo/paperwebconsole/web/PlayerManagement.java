package dev.dimo.paperwebconsole.web;

import com.destroystokyo.paper.profile.PlayerProfile;
import dev.dimo.paperwebconsole.WebConsolePlugin;
import io.javalin.http.HttpStatus;
import io.papermc.paper.ban.BanListType;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import org.bukkit.BanEntry;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.ban.ProfileBanList;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerKickEvent;

final class PlayerManagement {
    private static final int PAGE_SIZE = 25;
    private static final int MAX_NAME_LENGTH = 64;
    private static final String BAN_REASON = "Banned by a server administrator.";
    private static final Comparator<PlayerEntry> DISPLAY_ORDER = Comparator
        .comparing(PlayerEntry::name, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
        .thenComparing(PlayerEntry::uuid);

    private final WebConsolePlugin plugin;
    private final Server server;
    private final Clock clock;
    private volatile boolean stopped;

    PlayerManagement(WebConsolePlugin plugin, Clock clock) {
        this.plugin = plugin;
        this.server = plugin.getServer();
        this.clock = clock;
    }

    void stop() {
        stopped = true;
    }

    CompletableFuture<Snapshot> read(Runnable authorize, int onlinePage, int whitelistPage, int bansPage) {
        return onMainThread(authorize, () -> {
            List<PlayerEntry> online = server.getOnlinePlayers().stream().map(PlayerManagement::entry).toList();
            List<PlayerEntry> whitelist = server.getWhitelistedPlayers().stream().map(PlayerManagement::entry).toList();
            Instant now = clock.instant();
            List<PlayerEntry> bans = banList().<BanEntry<PlayerProfile>>getEntries().stream()
                .filter(entry -> isActive(entry, now))
                .map(BanEntry::getBanTarget)
                .map(profile -> new PlayerEntry(profile.getId(), displayName(profile.getName())))
                .toList();
            return new Snapshot(server.getOnlineMode(), server.hasWhitelist(), page(online, onlinePage),
                page(whitelist, whitelistPage), page(bans, bansPage));
        });
    }

    CompletableFuture<String> change(Runnable authorize, PlayerAction action, String clientIp) {
        return onMainThread(authorize, () -> switch (action.type()) {
            case WHITELIST_SET -> CompletableFuture.completedFuture(setWhitelist(action.enabled(), clientIp));
            case WHITELIST_REMOVE -> CompletableFuture.completedFuture(removeWhitelist(action.uuid(), clientIp));
            case UNBAN -> CompletableFuture.completedFuture(unban(action.uuid(), clientIp));
            case WHITELIST_ADD, BAN -> addOrBan(authorize, action, clientIp);
        }).thenCompose(result -> result);
    }

    private CompletableFuture<String> addOrBan(Runnable authorize, PlayerAction action, String clientIp) {
        if (action.uuid() != null) {
            Player live = server.getPlayer(action.uuid());
            if (live == null) {
                throw new Rejected(HttpStatus.NOT_FOUND, "That player has disconnected. Try their username.");
            }
            return CompletableFuture.completedFuture(addOrBanKnown(action.type(), live, clientIp));
        }

        String name = action.name();
        boolean onlineMode = server.getOnlineMode();
        OfflinePlayer known = findKnownPlayer(name, onlineMode);
        if (known != null) {
            return CompletableFuture.completedFuture(addOrBanKnown(action.type(), known, clientIp));
        }
        if (!onlineMode) {
            OfflinePlayer offline = server.getOfflinePlayer(name);
            UUID expected = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if (!expected.equals(offline.getUniqueId()) || !name.equals(offline.getName())) {
                throw new Rejected(HttpStatus.CONFLICT, "Paper did not return the exact offline profile. Select a connected player.");
            }
            return CompletableFuture.completedFuture(addOrBanKnown(action.type(), offline, clientIp));
        }

        return server.createProfileExact(null, name).update().orTimeout(8, TimeUnit.SECONDS)
            .thenCompose(profile -> onMainThread(authorize, () -> applyLookup(action, profile, clientIp)));
    }

    private OfflinePlayer findKnownPlayer(String name, boolean onlineMode) {
        OfflinePlayer cached = server.getOfflinePlayerIfCached(name);
        if (cached != null && matchesName(name, cached.getName(), onlineMode)) {
            return cached;
        }
        List<OfflinePlayer> matches = Stream.concat(server.getWhitelistedPlayers().stream(), server.getBannedPlayers().stream())
            .filter(player -> matchesName(name, player.getName(), onlineMode))
            .toList();
        if (matches.isEmpty()) {
            return null;
        }
        OfflinePlayer first = matches.getFirst();
        if (matches.stream().anyMatch(player -> !first.getUniqueId().equals(player.getUniqueId()))) {
            throw new Rejected(HttpStatus.CONFLICT, "Multiple stored profiles match that name. Select the connected player.");
        }
        return first;
    }

    private String applyLookup(PlayerAction action, PlayerProfile profile, String clientIp) {
        UUID uuid = profile.getId();
        String name = profile.getName();
        if (uuid == null || !matchesName(action.name(), name, true)) {
            throw new Rejected(HttpStatus.NOT_FOUND, "Paper could not resolve that Minecraft username.");
        }
        OfflinePlayer cached = server.getOfflinePlayerIfCached(name);
        if (cached != null && !uuid.equals(cached.getUniqueId())) {
            throw new Rejected(HttpStatus.CONFLICT, "Paper's current profile differs from the lookup. Select the connected player.");
        }
        if (action.type() == PlayerAction.Type.BAN) {
            return ban(profile, clientIp);
        }
        // The whitelist API requires an OfflinePlayer, including Paper's canonical name.
        if (cached == null || !matchesName(name, cached.getName(), true)) {
            throw new Rejected(HttpStatus.CONFLICT, "Paper resolved the name but has no matching cached whitelist profile. Try again.");
        }
        return addWhitelist(cached, clientIp);
    }

    private String addOrBanKnown(PlayerAction.Type type, OfflinePlayer player, String clientIp) {
        return type == PlayerAction.Type.BAN ? ban(player.getPlayerProfile(), clientIp) : addWhitelist(player, clientIp);
    }

    private String setWhitelist(boolean enabled, String clientIp) {
        if (server.hasWhitelist() != enabled) {
            server.setWhitelist(enabled);
            if (server.hasWhitelist() != enabled) {
                throw new Rejected(HttpStatus.CONFLICT, "Paper did not apply the requested whitelist state.");
            }
            audit(clientIp, enabled ? "enabled the whitelist" : "disabled the whitelist");
        }
        return enabled ? "Whitelist is on." : "Whitelist is off.";
    }

    private String addWhitelist(OfflinePlayer player, String clientIp) {
        if (player.isWhitelisted()) {
            return "Profile is already on the whitelist.";
        }
        player.setWhitelisted(true);
        audit(clientIp, "added " + player.getUniqueId() + " to the whitelist");
        return "Added to the whitelist.";
    }

    private String removeWhitelist(UUID uuid, String clientIp) {
        OfflinePlayer player = server.getWhitelistedPlayers().stream()
            .filter(entry -> uuid.equals(entry.getUniqueId()))
            .findFirst()
            .orElseThrow(() -> new Rejected(HttpStatus.NOT_FOUND, "That profile is no longer on the whitelist."));
        player.setWhitelisted(false);
        audit(clientIp, "removed " + uuid + " from the whitelist");
        return "Removed from the whitelist.";
    }

    private String ban(PlayerProfile profile, String clientIp) {
        ProfileBanList bans = banList();
        if (bans.isBanned(profile)) {
            return "Profile is already banned.";
        }
        if (bans.addBan(profile, BAN_REASON, (Instant) null, "Paper Web Console") == null) {
            throw new IllegalStateException("Paper did not create the profile ban.");
        }
        audit(clientIp, "banned " + profile.getId());
        Player live = server.getPlayer(profile.getId());
        if (live != null) {
            live.kick(Component.text(BAN_REASON), PlayerKickEvent.Cause.BANNED);
        }
        return "Profile banned.";
    }

    private String unban(UUID uuid, String clientIp) {
        ProfileBanList bans = banList();
        Instant now = clock.instant();
        PlayerProfile profile = bans.<BanEntry<PlayerProfile>>getEntries().stream()
            .filter(entry -> isActive(entry, now))
            .map(BanEntry::getBanTarget)
            .filter(target -> uuid.equals(target.getId()))
            .findFirst()
            .orElseThrow(() -> new Rejected(HttpStatus.NOT_FOUND, "That profile is no longer banned."));
        bans.pardon(profile);
        audit(clientIp, "unbanned " + uuid);
        return "Profile unbanned.";
    }

    private ProfileBanList banList() {
        return server.getBanList(BanListType.PROFILE);
    }

    private void audit(String clientIp, String action) {
        plugin.getLogger().info("Player management from " + clientIp + " " + action);
    }

    private <T> CompletableFuture<T> onMainThread(Runnable authorize, Supplier<T> operation) {
        CompletableFuture<T> result = new CompletableFuture<>();
        try {
            server.getScheduler().runTask(plugin, () -> {
                if (result.isDone()) {
                    return;
                }
                try {
                    if (stopped) {
                        throw new Rejected(HttpStatus.SERVICE_UNAVAILABLE, "Player management is restarting.");
                    }
                    authorize.run();
                    result.complete(operation.get());
                } catch (RuntimeException exception) {
                    result.completeExceptionally(exception);
                }
            });
        } catch (RuntimeException exception) {
            result.completeExceptionally(exception);
        }
        return result.orTimeout(5, TimeUnit.SECONDS);
    }

    private static boolean matchesName(String name, String knownName, boolean onlineMode) {
        return onlineMode ? name.equalsIgnoreCase(knownName) : name.equals(knownName);
    }

    private static boolean isActive(BanEntry<PlayerProfile> entry, Instant now) {
        Date expiration = entry.getExpiration();
        return expiration == null || expiration.toInstant().isAfter(now);
    }

    private static PlayerEntry entry(OfflinePlayer player) {
        return new PlayerEntry(player.getUniqueId(), displayName(player.getName()));
    }

    private static String displayName(String name) {
        return name == null || name.isBlank() ? null : name.substring(0, Math.min(name.length(), MAX_NAME_LENGTH));
    }

    private static Page page(Collection<PlayerEntry> entries, int requestedPage) {
        int pageCount = Math.max(1, Math.ceilDiv(entries.size(), PAGE_SIZE));
        int page = Math.min(requestedPage, pageCount);
        List<PlayerEntry> items = entries.stream().sorted(DISPLAY_ORDER)
            .skip((long) (page - 1) * PAGE_SIZE).limit(PAGE_SIZE).toList();
        return new Page(page, pageCount, entries.size(), items);
    }

    record Snapshot(boolean onlineMode, boolean whitelistEnabled, Page online, Page whitelist, Page bans) {
    }

    record Page(int page, int pageCount, int total, List<PlayerEntry> items) {
    }

    record PlayerEntry(UUID uuid, String name) {
    }

    static final class Rejected extends RuntimeException {
        final HttpStatus status;

        Rejected(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }
    }
}
