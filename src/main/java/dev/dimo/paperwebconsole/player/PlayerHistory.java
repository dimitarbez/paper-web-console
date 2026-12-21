package dev.dimo.paperwebconsole.player;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class PlayerHistory implements Listener {
    private final JavaPlugin plugin;
    private final Clock clock;
    private final PlayerHistoryStore store;
    private final Map<UUID, Player> connections = new HashMap<>();
    private volatile PaperPlayerRecords.Scan paper = new PaperPlayerRecords.Scan(HistoryAvailability.LOADING, Map.of());
    private volatile ArchivedPlayerLogins.Scan archives = new ArchivedPlayerLogins.Scan(Map.of(), false);
    private Thread indexer;
    private boolean loggedWriteFailure;

    public PlayerHistory(JavaPlugin plugin, Clock clock) {
        this.plugin = plugin;
        this.clock = clock;
        this.store = new PlayerHistoryStore(plugin.getDataFolder().toPath().resolve("player-history"));
    }

    public void start() {
        var server = plugin.getServer();
        server.getPluginManager().registerEvents(this, plugin);
        server.getOnlinePlayers().stream().filter(Player::isConnected)
            .forEach(player -> track(player, PlayerHistoryStore.Start.OBSERVED));

        World overworld = server.getWorld(NamespacedKey.minecraft("overworld"));
        Path playerData = overworld == null ? null : PlayerSavePath.locate(overworld.getWorldFolder().toPath());
        Path plugins = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        Path serverRoot = plugins == null ? null : plugins.getParent();
        Path logs = serverRoot == null ? null : serverRoot.resolve("logs");
        long startedAt = clock.millis();
        indexer = Thread.ofPlatform().daemon().name("paper-web-console-players").start(() -> {
            store.index();
            if (!Thread.currentThread().isInterrupted()) {
                var scanned = PaperPlayerRecords.scan(playerData, clock.millis());
                paper = scanned;
                if (scanned.availability() != HistoryAvailability.READY) {
                    plugin.getLogger().warning("Some Paper player saves could not be indexed. See the Players page for availability.");
                }
            }
            if (!Thread.currentThread().isInterrupted()) {
                archives = ArchivedPlayerLogins.scan(logs, ZoneId.systemDefault(), startedAt);
                long count = archives.visits().values().stream().mapToLong(List::size).sum();
                plugin.getLogger().info("Indexed " + count + " archived player logins across "
                    + archives.visits().size() + " profiles" + (archives.partial() ? " (partial archives)." : "."));
            }
        });
    }

    public void stop(long at) {
        HandlerList.unregisterAll(this);
        if (indexer != null) {
            indexer.interrupt();
        }
        var end = plugin.getServer().isStopping() ? PlayerHistoryStore.End.SERVER_STOP : PlayerHistoryStore.End.TRACKING_STOPPED;
        for (UUID uuid : connections.keySet()) {
            finish(uuid, at, end);
        }
        connections.clear();
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        track(event.getPlayer(), PlayerHistoryStore.Start.JOIN);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        if (connections.get(uuid) == player) {
            connections.remove(uuid);
            // Some Paper lifecycles disconnect players before disabling plugins.
            // Keep that distinct from a user disconnect even in that ordering.
            var reason = plugin.getServer().isStopping() ? PlayerHistoryStore.End.SERVER_STOP : PlayerHistoryStore.End.QUIT;
            finish(uuid, clock.millis(), reason);
        }
    }

    public Set<UUID> knownPlayers() {
        Set<UUID> uuids = new HashSet<>(paper.players().keySet());
        uuids.addAll(store.uuids());
        uuids.addAll(archives.visits().keySet());
        return uuids;
    }

    public Profile profile(UUID uuid) {
        var visits = archives.visits().get(uuid);
        var latest = visits == null || visits.isEmpty() ? null : visits.getFirst();
        return new Profile(store.summary(uuid), paper.players().get(uuid),
            latest == null ? null : latest.name(), latest == null ? null : latest.time());
    }

    public PlayerHistoryStore.Timeline timeline(UUID uuid) throws IOException {
        return store.timeline(uuid);
    }

    public List<Long> archivedLogins(UUID uuid, Long firstTrackedJoinAt) {
        long cutoff = firstTrackedJoinAt == null ? Long.MAX_VALUE : firstTrackedJoinAt - 2_000L;
        return archives.visits().getOrDefault(uuid, List.of()).stream()
            .filter(visit -> visit.time() < cutoff).map(ArchivedPlayerLogins.Visit::time).toList();
    }

    public boolean archivesPartial() {
        return archives.partial();
    }

    public HistoryAvailability paperAvailability() {
        return paper.availability();
    }

    public HistoryAvailability trackingAvailability() {
        return store.availability();
    }

    private void track(Player player, PlayerHistoryStore.Start start) {
        UUID uuid = player.getUniqueId();
        if (connections.get(uuid) == player) {
            return;
        }
        connections.remove(uuid);
        try {
            store.start(uuid, player.getName(), clock.millis(), start);
            connections.put(uuid, player);
        } catch (IOException exception) {
            warnWriteFailure(exception);
        }
    }

    private void finish(UUID uuid, long at, PlayerHistoryStore.End end) {
        try {
            store.finish(uuid, at, end);
        } catch (IOException exception) {
            warnWriteFailure(exception);
        }
    }

    private void warnWriteFailure(IOException exception) {
        store.markWriteFailure();
        if (!loggedWriteFailure) {
            plugin.getLogger().log(Level.WARNING, "Unable to save player session history.", exception);
            loggedWriteFailure = true;
        }
    }

    public record Profile(PlayerHistoryStore.Summary tracked, PaperPlayerRecords.Metadata paper, String archivedName, Long archivedLoginAt) {
        public boolean known() {
            return tracked != null || paper != null || archivedLoginAt != null;
        }

        public String name() {
            if (tracked != null && tracked.name() != null) return tracked.name();
            return paper != null && paper.name() != null ? paper.name() : archivedName;
        }
    }
}
