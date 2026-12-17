package dev.dimo.paperwebconsole.player;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

final class ArchivedPlayerLogins {
    private static final int MAX_FILES = 1024;
    private static final int MAX_COMPRESSED_BYTES = 8 * 1024 * 1024;
    private static final long SCAN_BYTES = 96L * 1024 * 1024;
    private static final long FILE_BYTES = 24L * 1024 * 1024;
    private static final Pattern FILE = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2})-(\\d{1,4})\\.log\\.gz$");
    private static final Pattern HEADER = Pattern.compile("^\\[(\\d{2}:\\d{2}:\\d{2})\\] \\[([^\\]]+)/INFO\\]: (.*)$");
    private static final Pattern PROFILE = Pattern.compile("UUID of player ([A-Za-z0-9_]{1,16}) is ([0-9a-fA-F-]{36})");
    private static final Pattern LOGIN = Pattern.compile("([A-Za-z0-9_]{1,16})\\[/[^\\]\\r\\n]{1,140}\\] logged in with entity id [0-9]+ at \\(");
    private static final Pattern COLOR = Pattern.compile("\\x1b\\[[0-?]*[ -/]*[@-~]");

    private ArchivedPlayerLogins() {}

    static Scan scan(Path directory, ZoneId zone, long cutoff) {
        Map<UUID, Map<Long, Visit>> visits = new HashMap<>();
        boolean partial = false;
        if (directory == null || !Files.isDirectory(directory)) return new Scan(Map.of(), false);
        List<Archive> archives = new ArrayList<>();
        try (var files = Files.newDirectoryStream(directory, "*.log.gz")) {
            for (Path path : files) {
                var name = FILE.matcher(path.getFileName().toString());
                if (!name.matches() || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue;
                try { archives.add(new Archive(path, LocalDate.parse(name.group(1)), Integer.parseInt(name.group(2)))); }
                catch (RuntimeException ignored) { partial = true; }
            }
        } catch (IOException exception) {
            return new Scan(Map.of(), true);
        }
        archives.sort(Comparator.comparing(Archive::day).thenComparingInt(Archive::sequence).reversed());
        if (archives.size() > MAX_FILES) partial = true;
        Limit budget = new Limit(SCAN_BYTES);
        for (Archive file : archives.subList(0, Math.min(archives.size(), MAX_FILES))) {
            if (Thread.currentThread().isInterrupted() || budget.left <= 0) { partial = true; break; }
            try {
                for (Visit visit : read(file, zone, cutoff, budget)) {
                    visits.computeIfAbsent(visit.uuid(), ignored -> new HashMap<>()).putIfAbsent(visit.time(), visit);
                }
            } catch (IOException | RuntimeException ignored) { partial = true; }
        }
        Map<UUID, List<Visit>> result = new HashMap<>();
        visits.forEach((id, values) -> result.put(id, values.values().stream()
            .sorted(Comparator.comparingLong(Visit::time).reversed()).limit(1000).toList()));
        return new Scan(Map.copyOf(result), partial);
    }

    private static List<Visit> read(Archive file, ZoneId zone, long cutoff, Limit budget) throws IOException {
        if (Files.size(file.path()) > MAX_COMPRESSED_BYTES) throw new IOException("Oversized archive");
        Map<String, Attempt> pending = new HashMap<>();
        List<Visit> visits = new ArrayList<>();
        int previous = -1;
        try (var raw = new BufferedInputStream(Files.newInputStream(file.path(), LinkOption.NOFOLLOW_LINKS));
             var reader = new BufferedReader(new InputStreamReader(new Limited(new GZIPInputStream(raw), budget), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted");
                if (line.length() > 4096) continue;
                var header = HEADER.matcher(COLOR.matcher(line).replaceAll(""));
                if (!header.matches()) continue;
                LocalTime parsed = LocalTime.parse(header.group(1));
                int time = parsed.toSecondOfDay();
                if (previous - time > 4 * 3600) throw new IOException("Ambiguous log date");
                previous = time;
                String thread = header.group(2), body = header.group(3);
                if (thread.startsWith("User Authenticator #")) {
                    var profile = PROFILE.matcher(body);
                    if (profile.matches()) {
                        String name = profile.group(1);
                        UUID uuid = UUID.fromString(profile.group(2));
                        Attempt older = pending.get(name);
                        boolean ambiguous = older != null && time >= older.seconds() && time - older.seconds() <= 90
                            && (older.ambiguous() || !older.uuid().equals(uuid));
                        pending.put(name, new Attempt(uuid, time, ambiguous));
                    }
                } else if (thread.equals("Server thread")) {
                    var login = LOGIN.matcher(body);
                    if (!login.lookingAt()) continue;
                    String name = login.group(1);
                    var attempt = pending.remove(name);
                    if (attempt == null || attempt.ambiguous() || time < attempt.seconds() || time - attempt.seconds() > 90) continue;
                    LocalDateTime at = LocalDateTime.of(file.day(), parsed);
                    var offsets = zone.getRules().getValidOffsets(at);
                    if (offsets.size() != 1) continue;
                    long millis = at.toInstant(offsets.getFirst()).toEpochMilli();
                    if (millis > 0 && millis < cutoff) visits.add(new Visit(attempt.uuid(), name, millis));
                }
            }
        }
        return visits;
    }

    private record Archive(Path path, LocalDate day, int sequence) {}
    private record Attempt(UUID uuid, int seconds, boolean ambiguous) {}
    record Visit(UUID uuid, String name, long time) {}
    record Scan(Map<UUID, List<Visit>> visits, boolean partial) {}
    private static final class Limit { private long left; Limit(long left) { this.left = left; } }
    private static final class Limited extends FilterInputStream {
        private final Limit total;
        private long left = FILE_BYTES;
        Limited(InputStream in, Limit total) { super(in); this.total = total; }
        private void used(int n) throws IOException {
            if (n > 0 && ((left -= n) < 0 | (total.left -= n) < 0)) throw new IOException("Archive scan limit");
        }
        @Override public int read() throws IOException {
            int value = in.read();
            if (value >= 0) used(1);
            return value;
        }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            int read = in.read(b, off, (int) Math.min(len, Math.min(left, total.left) + 1));
            used(read);
            return read;
        }
    }
}
