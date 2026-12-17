package dev.dimo.paperwebconsole.console;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class ConsoleLineParserTest {
    @Test
    void parsesPaperLogPrefixAndStripsAnsiSequences() {
        ConsoleLineParser parser = new ConsoleLineParser(Clock.fixed(Instant.parse("2026-03-24T12:00:00Z"), ZoneOffset.UTC), ZoneOffset.UTC);

        ConsoleEntry entry = parser.parseLogLine("\u001B[32m[12:30:45 INFO]: Done (1.23s)! For help, type \"help\"\u001B[0m", Instant.parse("2026-03-24T12:30:45Z"));

        assertEquals("2026-03-24 12:30:45", entry.timestamp());
        assertEquals("INFO", entry.level());
        assertEquals("Done (1.23s)! For help, type \"help\"", entry.text());
    }
    @Test
    void datesModernPaperLogsAcrossMidnightAndKeepsTheirLevel() {
        Instant now = Instant.parse("2026-12-17T00:00:04Z");
        var parser = new ConsoleLineParser(Clock.fixed(now, ZoneOffset.UTC), ZoneOffset.UTC);
        var line = parser.parseLogLine("[23:59:54] [Server thread/WARN]: Delayed tick", now);
        assertEquals("2026-12-16 23:59:54", line.timestamp());
        assertEquals("WARN", line.level());
        assertEquals("Delayed tick", line.text());
        var midnight = parser.parseLogLine("[00:00:01] [Server thread/INFO]: Ready", now);
        assertEquals("2026-12-17 00:00:01", midnight.timestamp());
    }

    @Test
    void commandsAndUnprefixedLogsUseTheServersDateAndTime() {
        Instant now = Instant.parse("2026-12-16T23:30:04Z");
        var parser = new ConsoleLineParser(Clock.fixed(now, ZoneOffset.UTC), ZoneOffset.ofHours(1));
        assertEquals("2026-12-17 00:30:04", parser.commandEntry("list", now).timestamp());
        assertEquals("2026-12-17 00:30:04", parser.parseLogLine("plain text", now).timestamp());
    }
}
