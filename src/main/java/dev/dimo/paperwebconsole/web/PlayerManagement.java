package dev.dimo.paperwebconsole.web;

import com.destroystokyo.paper.profile.PlayerProfile;
import dev.dimo.paperwebconsole.WebConsolePlugin;
import dev.dimo.paperwebconsole.player.HistoryAvailability;
import dev.dimo.paperwebconsole.player.PaperPlayerRecords;
import dev.dimo.paperwebconsole.player.PlayerHistory;
import dev.dimo.paperwebconsole.player.PlayerHistoryStore;
import io.javalin.http.HttpStatus;
import io.papermc.paper.ban.BanListType;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private static final String BAN_REASON = "Banned by a server administrator.";
    private static final String KICK_REASON = "Disconnected by a server administrator.";
    private static final Comparator<PlayerEntry> DISPLAY_ORDER = Comparator
        .comparing(PlayerEntry::name, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
        .thenComparing(PlayerEntry::uuid);

    private final WebConsolePlugin plugin;
    private final Server server;
    private final Clock clock;
    private final PlayerHistory history;
    private volatile boolean stopped;

    PlayerManagement(WebConsolePlugin plugin, Clock clock, PlayerHistory history) {
        this.plugin = plugin;
        this.server = plugin.getServer();
        this.clock = clock;
        this.history = history;
    }

    void stop() {
        stopped = true;
    }

    CompletableFuture<Snapshot> read(Runnable authorize, int onlinePage, int whitelistPage, int bansPage,
                                      PlayerDirectory.Query query) {
        return onMainThread(authorize, this::readNativeProfiles).thenApplyAsync(nativeProfiles -> {
            var paperRecords = history.paperAvailability();
            var tracking = history.trackingAvailability();
            Set<UUID> candidates = switch (query.filter()) {
                case ONLINE -> nativeProfiles.online().keySet();
                case WHITELIST -> nativeProfiles.whitelist().keySet();
                case BANNED -> nativeProfiles.bans().keySet();
                case PLAYED, OFFLINE -> {
                    Set<UUID> known = history.knownPlayers();
                    known.addAll(nativeProfiles.online().keySet());
                    yield known;
                }
            };
            var entries = candidates.stream().map(uuid -> directoryEntry(nativeProfiles, uuid, history.profile(uuid)));
            var directory = PlayerDirectory.search(entries, query);
            return new Snapshot(nativeProfiles.onlineMode(), nativeProfiles.whitelistEnabled(),
                page(nativeProfiles.online().values(), onlinePage), page(nativeProfiles.whitelist().values(), whitelistPage),
                page(nativeProfiles.bans().values(), bansPage), directory, paperRecords, tracking);
        });
    }

    CompletableFuture<Detail> detail(Runnable authorize, UUID uuid, int requestedPage) {
        return onMainThread(authorize, this::readNativeProfiles).thenApplyAsync(nativeProfiles -> {
            var profile = history.profile(uuid);
            var entry = directoryEntry(nativeProfiles, uuid, profile);
            if (!entry.played() && !entry.whitelisted() && !entry.banned()) {
                throw new Rejected(HttpStatus.NOT_FOUND, "No player record found for that UUID.");
            }
            return detail(entry, profile, requestedPage);
        });
    }

    private Detail detail(PlayerDirectory.Entry entry, PlayerHistory.Profile profile, int requestedPage) {
        try {
            var timeline = history.timeline(entry.uuid());
            var availability = history.trackingAvailability();
            if (profile.tracked() != null && timeline.sessions().isEmpty()) {
                availability = HistoryAvailability.UNAVAILABLE;
            }
            return new Detail(entry, profile.paper(), timeline.firstTrackedJoinAt(), timeline.truncated(),
                PlayerDirectory.page(timeline.sessions(), requestedPage), history.paperAvailability(), availability,
                history.archivedLogins(entry.uuid(), timeline.firstTrackedJoinAt()), history.archivesPartial());
        } catch (IOException exception) {
            return new Detail(entry, profile.paper(), null, false, PlayerDirectory.page(List.of(), 1),
                history.paperAvailability(), HistoryAvailability.UNAVAILABLE, history.archivedLogins(entry.uuid(), null), history.archivesPartial());
        }
    }

    private NativeProfiles readNativeProfiles() {
        List<PlayerEntry> online = server.getOnlinePlayers().stream().filter(Player::isConnected).map(PlayerManagement::entry).toList();
        List<PlayerEntry> whitelist = server.getWhitelistedPlayers().stream().map(PlayerManagement::entry).toList();
        Instant now = clock.instant();
        List<PlayerEntry> bans = banList().<BanEntry<PlayerProfile>>getEntries().stream()
            .filter(entry -> isActive(entry, now))
            .map(BanEntry::getBanTarget)
            .filter(profile -> profile.getId() != null)
            .map(profile -> new PlayerEntry(profile.getId(), PlayerHistoryStore.displayName(profile.getName())))
            .toList();
        return new NativeProfiles(server.getOnlineMode(), server.hasWhitelist(), index(online), index(whitelist), index(bans));
    }

    private static PlayerDirectory.Entry directoryEntry(NativeProfiles nativeProfiles, UUID uuid, PlayerHistory.Profile profile) {
        PlayerEntry online = nativeProfiles.online().get(uuid);
        PlayerEntry whitelisted = nativeProfiles.whitelist().get(uuid);
        PlayerEntry banned = nativeProfiles.bans().get(uuid);
        String name = online == null ? profile.name() : online.name();
        if (name == null && whitelisted != null) {
            name = whitelisted.name();
        }
        if (name == null && banned != null) {
            name = banned.name();
        }
        var latest = PlayerDirectory.lastSeen(profile.tracked(), profile.paper());
        var archiveAt = profile.archivedLoginAt();
        if (archiveAt != null && (latest == null || latest.source() == PlayerDirectory.Source.FILE_METADATA
                || (profile.tracked() == null && archiveAt > latest.at()))) {
            latest = new PlayerDirectory.Activity(archiveAt, PlayerDirectory.Source.ARCHIVED_LOGIN);
        }
        return new PlayerDirectory.Entry(uuid, name, online != null, online != null || profile.known(),
            whitelisted != null, banned != null, latest, PlayerDirectory.lastJoin(profile.tracked(), profile.paper(), archiveAt),
            profile.tracked() == null ? null : profile.tracked().lastDisconnectedAt());
    }

    CompletableFuture<String> change(Runnable authorize, PlayerAction action, String clientIp) {
        return onMainThread(authorize, () -> switch (action.type()) {
            case WHITELIST_SET -> CompletableFuture.completedFuture(setWhitelist(action.enabled(), clientIp));
            case WHITELIST_REMOVE -> CompletableFuture.completedFuture(removeWhitelist(action.uuid(), clientIp));
            case UNBAN -> CompletableFuture.completedFuture(unban(action.uuid(), clientIp));
            case KICK -> CompletableFuture.completedFuture(kick(action.uuid(), clientIp));
            case WHITELIST_ADD, BAN -> addOrBan(authorize, action, clientIp);
        }).thenCompose(result -> result);
    }

    private CompletableFuture<String> addOrBan(Runnable authorize, PlayerAction action, String clientIp) {
        if (action.uuid() != null) {
            return CompletableFuture.completedFuture(addOrBanExact(action.type(), action.uuid(), clientIp));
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

    private String addOrBanExact(PlayerAction.Type type, UUID uuid, String clientIp) {
        Player live = server.getPlayer(uuid);
        if (live != null) {
            return addOrBanKnown(type, live, clientIp);
        }
        var profile = history.profile(uuid);
        OfflinePlayer whitelistEntry = server.getWhitelistedPlayers().stream()
            .filter(player -> uuid.equals(player.getUniqueId())).findFirst().orElse(null);
        PlayerProfile banEntry = activeBan(uuid);
        if (!profile.known() && whitelistEntry == null && banEntry == null) {
            throw new Rejected(HttpStatus.NOT_FOUND, "No stored profile found for that UUID.");
        }
        String name = profile.name();
        if (name == null && whitelistEntry != null) {
            name = profileName(whitelistEntry);
        }
        if (name == null && banEntry != null) {
            name = banEntry.getName();
        }
        if (type == PlayerAction.Type.BAN) {
            return ban(server.createProfileExact(uuid, PlayerAction.isUsername(name) ? name : null), clientIp);
        }
        if (whitelistEntry != null) {
            return "Profile is already on the whitelist.";
        }
        if (PlayerAction.isUsername(name)) {
            OfflinePlayer cached = server.getOfflinePlayerIfCached(name);
            if (cached != null && uuid.equals(cached.getUniqueId())) {
                return addWhitelist(cached, clientIp);
            }
        }
        // Paper's native whitelist is keyed by UUID. A name lookup can return a different account.
        return addWhitelist(server.getOfflinePlayer(uuid), clientIp);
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
        PlayerProfile profile = activeBan(uuid);
        if (profile == null) {
            throw new Rejected(HttpStatus.NOT_FOUND, "That profile is no longer banned.");
        }
        banList().pardon(profile);
        audit(clientIp, "unbanned " + uuid);
        return "Profile unbanned.";
    }

    private PlayerProfile activeBan(UUID uuid) {
        Instant now = clock.instant();
        return banList().<BanEntry<PlayerProfile>>getEntries().stream()
            .filter(entry -> isActive(entry, now))
            .map(BanEntry::getBanTarget)
            .filter(target -> uuid.equals(target.getId()))
            .findFirst()
            .orElse(null);
    }

    private String kick(UUID uuid, String clientIp) {
        Player player = server.getPlayer(uuid);
        if (player == null || !player.isConnected()) {
            throw new Rejected(HttpStatus.NOT_FOUND, "That player is no longer connected.");
        }
        audit(clientIp, "requested a kick for " + uuid);
        player.kick(Component.text(KICK_REASON), PlayerKickEvent.Cause.PLUGIN);
        return "Kick requested.";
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
        return new PlayerEntry(player.getUniqueId(), PlayerHistoryStore.displayName(profileName(player)));
    }

    private static String profileName(OfflinePlayer player) {
        return player instanceof Player ? player.getName() : player.getPlayerProfile().getName();
    }

    private static Map<UUID, PlayerEntry> index(List<PlayerEntry> players) {
        Map<UUID, PlayerEntry> result = new HashMap<>();
        for (PlayerEntry player : players) {
            result.put(player.uuid(), player);
        }
        return result;
    }

    private static PlayerDirectory.Page<PlayerEntry> page(Collection<PlayerEntry> entries, int requestedPage) {
        return PlayerDirectory.page(entries.stream().sorted(DISPLAY_ORDER).toList(), requestedPage);
    }

    record Snapshot(boolean onlineMode, boolean whitelistEnabled, PlayerDirectory.Page<PlayerEntry> online,
                    PlayerDirectory.Page<PlayerEntry> whitelist, PlayerDirectory.Page<PlayerEntry> bans,
                    PlayerDirectory.Page<PlayerDirectory.Entry> directory, HistoryAvailability paperRecords,
                    HistoryAvailability tracking) {
    }

    record Detail(PlayerDirectory.Entry player, PaperPlayerRecords.Metadata paper, Long firstTrackedJoinAt,
                  boolean truncated, PlayerDirectory.Page<PlayerHistoryStore.Session> sessions,
                  HistoryAvailability paperRecords, HistoryAvailability tracking, List<Long> archivedLogins, boolean archivesPartial) {
    }

    record PlayerEntry(UUID uuid, String name) {
    }

    private record NativeProfiles(boolean onlineMode, boolean whitelistEnabled, Map<UUID, PlayerEntry> online,
                                  Map<UUID, PlayerEntry> whitelist, Map<UUID, PlayerEntry> bans) {
    }

    static final class Rejected extends RuntimeException {
        final HttpStatus status;

        Rejected(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }
    }
}
