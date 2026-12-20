package dev.dimo.paperwebconsole.analytics;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.UUID;
import org.bukkit.plugin.Plugin;

/** Optional Paper integration; the report engine itself has no Bukkit dependency. */
public final class PlanSource {
    private PlanSource() {}
    public static PlanAnalytics create(Clock clock, Plugin plan) {
        return new PlanAnalytics(clock, () -> {
            if (plan == null || !plan.isEnabled()) throw new PlanAnalytics.Unavailable("Plan is not running on this server.");
            Path dir = plan.getDataFolder().toPath();
            if (!"SQLite".equalsIgnoreCase(PlanSetting.scalar(dir.resolve("config.yml"), "Database", "Type")))
                throw new PlanAnalytics.Unavailable("This integration requires Plan’s local SQLite storage.");
            Path file = dir.resolve("database.db");
            String id = PlanSetting.scalar(dir.resolve("ServerInfoFile.yml"), "Server", "UUID");
            if (!Files.isRegularFile(file) || id == null) throw new PlanAnalytics.Unavailable("Plan has not initialized its local database and server identity.");
            UUID.fromString(id);
            // The standard Paper runtime provides this driver. No Plan internals, network requests or extra copies of history.
            return new PlanAnalytics.Database(PlanAnalytics.readOnly(file), id);
        });
    }
}
