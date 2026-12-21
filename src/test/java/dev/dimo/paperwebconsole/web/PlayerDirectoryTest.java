package dev.dimo.paperwebconsole.web;

import static dev.dimo.paperwebconsole.player.PlayerHistoryStore.End.INTERRUPTED;
import static dev.dimo.paperwebconsole.player.PlayerHistoryStore.End.QUIT;
import static dev.dimo.paperwebconsole.player.PlayerHistoryStore.Start.JOIN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import dev.dimo.paperwebconsole.player.PaperPlayerRecords;
import dev.dimo.paperwebconsole.player.PlayerHistoryStore;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class PlayerDirectoryTest {
    @Test
    void accessEntriesDoNotCountAsPlayedAndUuidSearchDistinguishesEqualNames() {
        var veteran = player(1, "SameName", false, true, false, false);
        var active = player(2, "SameName", true, true, true, false);
        var whitelistOnly = player(3, "WhitelistOnly", false, false, true, false);
        var banOnly = player(4, "BanOnly", false, false, false, true);
        var players = List.of(veteran, active, whitelistOnly, banOnly);

        assertEquals(List.of(active, veteran), search(players.stream(), "", "played"));
        assertEquals(List.of(veteran), search(players.stream(), "sAmEnAmE", "offline"));
        assertEquals(List.of(active), search(players.stream(), "", "online"));
        assertEquals(List.of(active, whitelistOnly), search(players.stream(), "", "whitelist"));
        assertEquals(List.of(banOnly), search(players.stream(), "", "banned"));
        assertEquals(List.of(veteran), search(players.stream(), veteran.uuid().toString(), "played"));
        assertEquals(List.of(active), search(players.stream(), active.uuid().toString().replace("-", ""), "played"));
    }

    @Test
    void appliesDeterministicOrderingBeforePagingAndClampsPastTheEnd() {
        var entries = IntStream.rangeClosed(1, 27).mapToObj(number -> player(number, "Player", false, true, false, false));
        var page = PlayerDirectory.search(entries, PlayerDirectory.Query.parse("999", null, null));
        assertEquals(2, page.page());
        assertEquals(2, page.pageCount());
        assertEquals(27, page.total());
        assertEquals(List.of(new UUID(0, 26), new UUID(0, 27)), page.items().stream().map(PlayerDirectory.Entry::uuid).toList());
        assertThrows(IllegalArgumentException.class, () -> PlayerDirectory.Query.parse(null, "a".repeat(65), null));
        assertThrows(IllegalArgumentException.class, () -> PlayerDirectory.Query.parse(null, null, "invalid"));
        assertThrows(IllegalArgumentException.class, () -> PlayerDirectory.Query.parse("0", null, null));
    }

    @Test
    void showsPaperSavedActivityAndFileMetadataWithTheirOwnProvenance() {
        var metadata = new PaperPlayerRecords.Metadata("Veteran", 1_000L, 2_000L, 3_000L, 9_000L);
        assertEquals(new PlayerDirectory.Activity(3_000, PlayerDirectory.Source.PAPER_SAVE), PlayerDirectory.lastSeen(null, metadata));
        var fallback = new PaperPlayerRecords.Metadata(null, null, null, null, 9_000L);
        assertEquals(new PlayerDirectory.Activity(9_000, PlayerDirectory.Source.FILE_METADATA), PlayerDirectory.lastSeen(null, fallback));
        assertNull(PlayerDirectory.lastSeen(null, null));

        var tracked = new PlayerHistoryStore.Summary("Veteran", new PlayerHistoryStore.Session(1_000, JOIN, QUIT, 2_500L), 1_000L, 2_500L);
        assertEquals(new PlayerDirectory.Activity(2_500, PlayerDirectory.Source.TRACKED_QUIT), PlayerDirectory.lastSeen(tracked, metadata));
        var laterLogin = new PaperPlayerRecords.Metadata("Veteran", 1_000L, 3_500L, null, 9_000L);
        assertEquals(new PlayerDirectory.Activity(3_500, PlayerDirectory.Source.PAPER_LOGIN), PlayerDirectory.lastSeen(tracked, laterLogin));
    }

    @Test
    void directoryUsesOnlyKnownJoinsAndLabelsTheirSource() {
        var saveOnly = new PaperPlayerRecords.Metadata(null, 500L, null, 3_000L, 9_000L);
        assertNull(PlayerDirectory.lastJoin(null, saveOnly, null));
        var tracked = new PlayerHistoryStore.Summary("Player", new PlayerHistoryStore.Session(1_000, JOIN, QUIT, 1_500L), 1_000L, 1_500L);
        var tied = new PaperPlayerRecords.Metadata("Player", 500L, 1_000L, 3_000L, 9_000L);
        assertEquals(new PlayerDirectory.Activity(1_000, PlayerDirectory.Source.TRACKED_JOIN), PlayerDirectory.lastJoin(tracked, tied, 1_000L));
        var later = new PaperPlayerRecords.Metadata("Player", 500L, 2_000L, 3_000L, 9_000L);
        assertEquals(new PlayerDirectory.Activity(2_000, PlayerDirectory.Source.PAPER_LOGIN), PlayerDirectory.lastJoin(tracked, later, 1_900L));
        assertEquals(new PlayerDirectory.Activity(2_500, PlayerDirectory.Source.ARCHIVED_LOGIN), PlayerDirectory.lastJoin(tracked, later, 2_500L));
    }

    @Test
    void interruptedSessionJsonDoesNotExposeAnEndOrStorageIdentifier() {
        var session = new PlayerHistoryStore.Session(1_000, JOIN, INTERRUPTED, null);
        var json = JsonParser.parseString(new Gson().toJson(session)).getAsJsonObject();
        assertEquals("JOIN", json.get("start").getAsString());
        assertEquals("INTERRUPTED", json.get("end").getAsString());
        assertEquals(1_000, json.get("at").getAsLong());
        assertFalse(json.has("endedAt"));
        assertFalse(json.has("id"));
    }

    private static List<PlayerDirectory.Entry> search(Stream<PlayerDirectory.Entry> players, String query, String filter) {
        return PlayerDirectory.search(players, PlayerDirectory.Query.parse(null, query, filter)).items();
    }

    private static PlayerDirectory.Entry player(int id, String name, boolean online, boolean played, boolean whitelist, boolean banned) {
        return new PlayerDirectory.Entry(new UUID(0, id), name, online, played, whitelist, banned, null, null, null);
    }
}
