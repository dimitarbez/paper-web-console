package dev.dimo.paperwebconsole.player;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PaperPlayerRecordsTest {
    private static final UUID PLAYER = UUID.fromString("e64441be-2588-4be8-9ea5-723bf3c7b752");
    private static final UUID OTHER = UUID.fromString("7081b773-1f3f-4fa9-a33e-73ece88e141f");
    private static final long NOW = 10_000;

    @TempDir
    Path directory;

    @Test
    void readsSavedJoinFieldsSeparatelyFromSaveAndModifiedTimestamps() throws IOException {
        var file = save(PLAYER, PLAYER, output -> {
            tag(output, 10, "bukkit");
            tag(output, 8, "lastKnownName");
            output.writeUTF("Veteran");
            longTag(output, "firstPlayed", 1_000);
            longTag(output, "lastPlayed", 4_000);
            output.writeByte(0);
            tag(output, 10, "Paper");
            longTag(output, "LastLogin", 3_000);
            longTag(output, "LastSeen", 5_000);
            output.writeByte(0);
            tag(output, 9, "Inventory");
            output.writeByte(10);
            output.writeInt(1);
            tag(output, 8, "id");
            output.writeUTF("minecraft:stone");
            output.writeByte(0);
        });
        var record = PaperPlayerRecords.read(file, PLAYER, NOW);
        assertEquals(new PaperPlayerRecords.Metadata("Veteran", 1_000L, 3_000L, 5_000L, 8_000L), record);
    }

    @Test
    void doesNotTurnAbsentOrInvalidDatesIntoJoinRecords() throws IOException {
        var file = save(PLAYER, PLAYER, output -> {
            tag(output, 10, "bukkit");
            longTag(output, "firstPlayed", 0);
            longTag(output, "lastPlayed", 4_000);
            output.writeByte(0);
            tag(output, 10, "Paper");
            longTag(output, "LastLogin", NOW + 1);
            output.writeByte(0);
            // A similarly named root tag is unrelated to Paper's nested fields.
            longTag(output, "Paper.LastLogin", 2_000);
        });
        assertEquals(new PaperPlayerRecords.Metadata(null, null, null, 4_000L, 8_000L),
            PaperPlayerRecords.read(file, PLAYER, NOW));
    }

    @Test
    void onlyIndexesRecognizablePlayerSaves() throws IOException {
        save(PLAYER, PLAYER, output -> {});
        save(OTHER, PLAYER, output -> {});
        Files.writeString(directory.resolve("whitelist.json"), "[]");
        Files.writeString(directory.resolve("banned-players.json"), "[]");
        Files.writeString(directory.resolve("usercache.json"), "[]");
        Files.writeString(directory.resolve(UUID.randomUUID() + ".dat_old"), "old backup");

        var scanned = PaperPlayerRecords.scan(directory, NOW);
        assertEquals(HistoryAvailability.PARTIAL, scanned.availability());
        assertEquals(Set.of(PLAYER), scanned.players().keySet());
        assertNull(scanned.players().get(PLAYER).firstJoinedAt());
        assertEquals(8_000L, scanned.players().get(PLAYER).fileModifiedAt());
        assertEquals(HistoryAvailability.UNAVAILABLE, PaperPlayerRecords.scan(directory.resolve("missing"), NOW).availability());
    }

    @Test
    void rejectsExcessiveNbtDepthWithoutChangingTheSave() throws IOException {
        var file = save(PLAYER, PLAYER, output -> {
            for (int index = 0; index < 80; index++) {
                tag(output, 10, "nested");
            }
            for (int index = 0; index < 80; index++) {
                output.writeByte(0);
            }
        });
        long bytes = Files.size(file);
        assertThrows(IOException.class, () -> PaperPlayerRecords.read(file, PLAYER, NOW));
        assertEquals(bytes, Files.size(file));
    }

    private Path save(UUID fileUuid, UUID storedUuid, Tags tags) throws IOException {
        Path file = directory.resolve(fileUuid + ".dat");
        try (var output = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(file)))) {
            tag(output, 10, "");
            tag(output, 11, "UUID");
            output.writeInt(4);
            output.writeInt((int) (storedUuid.getMostSignificantBits() >>> 32));
            output.writeInt((int) storedUuid.getMostSignificantBits());
            output.writeInt((int) (storedUuid.getLeastSignificantBits() >>> 32));
            output.writeInt((int) storedUuid.getLeastSignificantBits());
            tags.write(output);
            output.writeByte(0);
        }
        Files.setLastModifiedTime(file, FileTime.fromMillis(8_000));
        return file;
    }

    private static void tag(DataOutputStream output, int type, String key) throws IOException {
        output.writeByte(type);
        output.writeUTF(key);
    }

    private static void longTag(DataOutputStream output, String key, long value) throws IOException {
        tag(output, 4, key);
        output.writeLong(value);
    }

    @FunctionalInterface
    private interface Tags {
        void write(DataOutputStream output) throws IOException;
    }
}
