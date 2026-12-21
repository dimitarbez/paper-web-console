package dev.dimo.paperwebconsole.player;

import static dev.dimo.paperwebconsole.player.PlayerHistoryStore.End.ACTIVE;
import static dev.dimo.paperwebconsole.player.PlayerHistoryStore.End.INTERRUPTED;
import static dev.dimo.paperwebconsole.player.PlayerHistoryStore.End.QUIT;
import static dev.dimo.paperwebconsole.player.PlayerHistoryStore.End.SERVER_STOP;
import static dev.dimo.paperwebconsole.player.PlayerHistoryStore.End.TRACKING_STOPPED;
import static dev.dimo.paperwebconsole.player.PlayerHistoryStore.Start.JOIN;
import static dev.dimo.paperwebconsole.player.PlayerHistoryStore.Start.OBSERVED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlayerHistoryStoreTest {
    private static final UUID PLAYER = UUID.fromString("e64441be-2588-4be8-9ea5-723bf3c7b752");
    private static final UUID OTHER = UUID.fromString("7081b773-1f3f-4fa9-a33e-73ece88e141f");

    @TempDir
    Path directory;

    @Test
    void sessionsSurviveRestartAndUseUuidThroughRenamesAndNameReuse() throws IOException {
        var first = new PlayerHistoryStore(directory);
        first.start(PLAYER, "OldName", 1_000, JOIN);
        assertEquals(ACTIVE, first.summary(PLAYER).latest().end());
        first.finish(PLAYER, 2_000, QUIT);

        var second = new PlayerHistoryStore(directory);
        second.index();
        assertEquals(HistoryAvailability.READY, second.availability());
        assertEquals(new PlayerHistoryStore.Session(1_000, JOIN, QUIT, 2_000L), second.summary(PLAYER).latest());
        second.start(PLAYER, "NewName", 3_000, JOIN);
        second.start(OTHER, "OldName", 3_100, JOIN);
        second.finish(PLAYER, 4_000, SERVER_STOP);
        second.finish(OTHER, 4_000, SERVER_STOP);

        var restored = new PlayerHistoryStore(directory);
        restored.index();
        var timeline = restored.timeline(PLAYER);
        assertEquals(1_000L, timeline.firstTrackedJoinAt());
        assertEquals(List.of(new PlayerHistoryStore.Session(3_000, JOIN, SERVER_STOP, 4_000L),
            new PlayerHistoryStore.Session(1_000, JOIN, QUIT, 2_000L)), timeline.sessions());
        assertEquals("NewName", restored.summary(PLAYER).name());
        assertEquals("OldName", restored.summary(OTHER).name());
        assertEquals(Set.of(PLAYER, OTHER), restored.uuids());
    }

    @Test
    void directoryKeepsLastRealJoinAndQuitAcrossReconnectAndRestarts() throws IOException {
        var store = new PlayerHistoryStore(directory);
        store.start(PLAYER, "Player", 100, OBSERVED);
        store.finish(PLAYER, 110, TRACKING_STOPPED);
        assertNull(store.summary(PLAYER).lastJoinedAt());
        assertNull(store.summary(PLAYER).lastDisconnectedAt());
        store.start(PLAYER, "Player", 200, JOIN);
        store.finish(PLAYER, 250, QUIT);
        store.start(PLAYER, "Player", 300, JOIN);
        assertEquals(300L, store.summary(PLAYER).lastJoinedAt());
        assertEquals(250L, store.summary(PLAYER).lastDisconnectedAt());
        store.finish(PLAYER, 400, SERVER_STOP);
        store.start(PLAYER, "Player", 450, OBSERVED);
        var restored = new PlayerHistoryStore(directory);
        restored.index();
        assertEquals(INTERRUPTED, restored.summary(PLAYER).latest().end());
        assertEquals(300L, restored.summary(PLAYER).lastJoinedAt());
        assertEquals(250L, restored.summary(PLAYER).lastDisconnectedAt());
        restored.start(PLAYER, "Player", 500, OBSERVED);
        restored.finish(PLAYER, 550, QUIT);
        assertEquals(300L, restored.summary(PLAYER).lastJoinedAt());
        assertEquals(550L, restored.summary(PLAYER).lastDisconnectedAt());
    }

    @Test
    void abandonedOpenSessionHasNoEndAndCannotBeClosedByLaterQuit() throws IOException {
        var beforeCrash = new PlayerHistoryStore(directory);
        beforeCrash.start(PLAYER, "Player", 1_000, JOIN);

        var afterRestart = new PlayerHistoryStore(directory);
        afterRestart.index();
        afterRestart.finish(PLAYER, 6_000, QUIT);
        var interrupted = new PlayerHistoryStore.Session(1_000, JOIN, INTERRUPTED, null);
        assertEquals(interrupted, afterRestart.timeline(PLAYER).sessions().getFirst());

        afterRestart.start(PLAYER, "Player", 7_000, JOIN);
        afterRestart.finish(PLAYER, 8_000, QUIT);
        assertEquals(List.of(new PlayerHistoryStore.Session(7_000, JOIN, QUIT, 8_000L), interrupted),
            afterRestart.timeline(PLAYER).sessions());
    }

    @Test
    void observingAnExistingConnectionDoesNotInventItsJoin() throws IOException {
        var store = new PlayerHistoryStore(directory);
        store.start(PLAYER, "Player", 1_000, OBSERVED);
        store.finish(PLAYER, 2_000, TRACKING_STOPPED);
        var timeline = new PlayerHistoryStore(directory).timeline(PLAYER);
        assertNull(timeline.firstTrackedJoinAt());
        assertEquals(List.of(new PlayerHistoryStore.Session(1_000, OBSERVED, TRACKING_STOPPED, 2_000L)), timeline.sessions());
    }

    @Test
    void retentionKeepsFirstTrackedJoinAndBoundsTheTimeline() throws IOException {
        var store = new PlayerHistoryStore(directory);
        for (int number = 1; number <= PlayerHistoryStore.SESSION_LIMIT + 2; number++) {
            store.start(PLAYER, "Player", number * 10L, JOIN);
            store.finish(PLAYER, number * 10L + 1, QUIT);
        }
        var timeline = new PlayerHistoryStore(directory).timeline(PLAYER);
        assertTrue(timeline.truncated());
        assertEquals(10L, timeline.firstTrackedJoinAt());
        assertEquals(PlayerHistoryStore.SESSION_LIMIT, timeline.sessions().size());
        assertEquals(30L, timeline.sessions().getLast().at());
        try (var files = Files.list(directory)) {
            assertEquals(List.of(PLAYER + ".json"), files.map(file -> file.getFileName().toString()).toList());
        }
    }

    @Test
    void corruptFileIsPreservedAndDoesNotMakeOtherProfilesUnavailable() throws IOException {
        var original = new PlayerHistoryStore(directory);
        original.start(OTHER, "Other", 1_000, JOIN);
        original.finish(OTHER, 2_000, QUIT);
        Path file = directory.resolve(PLAYER + ".json");
        Files.writeString(file, "{\"version\":1,\"sessions\":[{\"at\":1,\"start\":\"JOIN\",\"end\":\"ACTIVE\"}]}");

        var restored = new PlayerHistoryStore(directory);
        restored.index();
        assertEquals(HistoryAvailability.PARTIAL, restored.availability());
        assertEquals(Set.of(OTHER), restored.uuids());
        assertThrows(IOException.class, () -> restored.start(PLAYER, "Player", 3_000, JOIN));
        assertTrue(Files.readString(file).contains("ACTIVE"));
        assertFalse(restored.timeline(OTHER).sessions().isEmpty());
    }

    @Test
    void failedQuitWriteDoesNotLeaveTheInMemorySummaryActive() throws IOException {
        var store = new PlayerHistoryStore(directory);
        store.start(PLAYER, "Player", 1_000, JOIN);
        Files.writeString(directory.resolve(PLAYER + ".json"), "corrupt");
        assertThrows(IOException.class, () -> store.finish(PLAYER, 2_000, QUIT));
        assertEquals(INTERRUPTED, store.summary(PLAYER).latest().end());
        assertNull(store.summary(PLAYER).latest().endedAt());
    }
}
