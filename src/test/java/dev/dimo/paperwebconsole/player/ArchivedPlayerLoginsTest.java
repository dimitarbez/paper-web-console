package dev.dimo.paperwebconsole.player;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArchivedPlayerLoginsTest {
    @TempDir Path directory;
    private static final UUID CEDAR = UUID.fromString("efce1ba5-7570-3f5c-a54e-2f1161292daf");
    private static final long CUTOFF = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli();

    @Test void usesOnlySuccessfulAndUnambiguousLoginsAndDeduplicates() throws Exception {
        String valid = """
            [08:41:38] [User Authenticator #0/INFO]: UUID of player CedarBuilder is efce1ba5-7570-3f5c-a54e-2f1161292daf
            [08:41:39] [Server thread/INFO]: CedarBuilder[/127.0.0.1:50000] logged in with entity id 8 at ([world]1,1,1)
            """;
        archive("2026-08-15-1.log.gz", valid + """
            [08:41:47] [Server thread/INFO]: Orphan[/127.0.0.1:50001] logged in with entity id 9 at ([world]1,1,1)
            [08:42:00] [User Authenticator #0/INFO]: UUID of player Ambiguous is efce1ba5-7570-3f5c-a54e-2f1161292daf
            [08:42:01] [User Authenticator #0/INFO]: UUID of player Ambiguous is 6b7d7bf5-5aaf-39d3-89d3-7bcc38baa2eb
            [08:42:04] [Server thread/INFO]: Ambiguous[/127.0.0.1:50002] logged in with entity id 11 at ([world]1,1,1)
            """);
        archive("2026-08-15-2.log.gz", valid);
        archive("2026-12-15-1.log.gz", valid);
        var result = ArchivedPlayerLogins.scan(directory, ZoneId.of("Etc/UTC"), CUTOFF);
        assertFalse(result.partial());
        assertEquals(1, result.visits().size());
        var visits = result.visits().get(CEDAR);
        assertEquals(1, visits.size());
        assertEquals("CedarBuilder", visits.getFirst().name());
        assertEquals(Instant.parse("2026-08-15T08:41:39Z").toEpochMilli(), visits.getFirst().time());
    }

    @Test void skipsLogsWithAmbiguousDateOrUnreadableContents() throws Exception {
        archive("2026-08-15-1.log.gz", """
            [23:41:38] [User Authenticator #0/INFO]: UUID of player CedarBuilder is efce1ba5-7570-3f5c-a54e-2f1161292daf
            [01:41:39] [Server thread/INFO]: CedarBuilder[/127.0.0.1:50000] logged in with entity id 8 at ([world]1,1,1)
            """);
        Files.writeString(directory.resolve("2026-08-15-2.log.gz"), "not gzip");
        var result = ArchivedPlayerLogins.scan(directory, ZoneId.of("Etc/UTC"), CUTOFF);
        assertTrue(result.partial());
        assertTrue(result.visits().isEmpty());
    }

    private void archive(String name, String lines) throws Exception {
        try (var out = new GZIPOutputStream(Files.newOutputStream(directory.resolve(name)))) {
            out.write(lines.getBytes(StandardCharsets.UTF_8));
        }
    }
}
