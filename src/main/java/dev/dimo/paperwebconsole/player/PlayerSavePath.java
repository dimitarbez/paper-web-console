package dev.dimo.paperwebconsole.player;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

final class PlayerSavePath {
    private PlayerSavePath() {}

    static Path locate(Path worldFolder) {
        if (worldFolder == null) return null;
        Path path = worldFolder.toAbsolutePath().normalize();
        Path latest = path.resolve("players").resolve("data");
        if (Files.isDirectory(latest, LinkOption.NOFOLLOW_LINKS)) return latest;
        // Paper 26 resolves World#getWorldFolder() to <level>/dimensions/<namespace>/<dimension>.
        Path dimensions = path.getParent() == null ? null : path.getParent().getParent();
        if (dimensions != null && dimensions.getFileName() != null && "dimensions".equals(dimensions.getFileName().toString())
                    && dimensions.getParent() != null) {
            latest = dimensions.getParent().resolve("players").resolve("data");
            if (Files.isDirectory(latest, LinkOption.NOFOLLOW_LINKS)) return latest;
            return dimensions.getParent().resolve("playerdata");
        }
        return path.resolve("playerdata");
    }
}
