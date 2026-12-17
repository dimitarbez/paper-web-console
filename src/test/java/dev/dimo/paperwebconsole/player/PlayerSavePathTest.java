package dev.dimo.paperwebconsole.player;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlayerSavePathTest {
    @TempDir Path temp;

    @Test void findsModernSharedSaveDirectoryFromDimensionFolder() throws Exception {
        Path level = Files.createDirectories(temp.resolve("fixture-world"));
        Path modern = Files.createDirectories(level.resolve("players/data"));
        Path dim = Files.createDirectories(level.resolve("dimensions/minecraft/overworld"));
        assertEquals(modern, PlayerSavePath.locate(dim));
        assertEquals(modern, PlayerSavePath.locate(level));
    }

    @Test void preservesLegacyLayoutAndDoesNotLookInUnrelatedSiblings() throws Exception {
        Path actual = Files.createDirectories(temp.resolve("primary-world/playerdata"));
        Files.createDirectories(temp.resolve("other-world/players/data"));
        assertEquals(actual, PlayerSavePath.locate(actual.getParent()));
        assertNull(PlayerSavePath.locate(null));
    }
}
