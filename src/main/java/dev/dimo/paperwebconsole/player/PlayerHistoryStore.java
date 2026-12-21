package dev.dimo.paperwebconsole.player;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class PlayerHistoryStore {
    static final int SESSION_LIMIT = 100;
    private static final int FILE_VERSION = 1;
    private static final int MAX_FILE_BYTES = 64 * 1024;
    private static final Gson GSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    private static final StoredHistory EMPTY = new StoredHistory(FILE_VERSION, null, null, false, List.of());

    private final Path directory;
    private final ConcurrentHashMap<UUID, StoredProfile> profiles = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, UUID> activeSessions = new ConcurrentHashMap<>();
    private volatile HistoryAvailability indexState = HistoryAvailability.LOADING;
    private volatile boolean writeFailed;

    PlayerHistoryStore(Path directory) {
        this.directory = directory;
    }

    void index() {
        boolean skipped = false;
        try {
            Files.createDirectories(directory);
            try (var files = Files.newDirectoryStream(directory, "*.json")) {
                for (Path path : files) {
                    if (Thread.currentThread().isInterrupted()) {
                        return;
                    }
                    UUID uuid = PaperPlayerRecords.uuidFromFile(path, ".json");
                    if (uuid != null) {
                        try {
                            StoredHistory history = read(uuid);
                            if (!history.sessions().isEmpty()) {
                                profiles.putIfAbsent(uuid, summarize(history));
                            }
                        } catch (IOException exception) {
                            skipped = true;
                        }
                    }
                }
            }
            indexState = skipped ? HistoryAvailability.PARTIAL : HistoryAvailability.READY;
        } catch (IOException | DirectoryIteratorException exception) {
            indexState = profiles.isEmpty() ? HistoryAvailability.UNAVAILABLE : HistoryAvailability.PARTIAL;
        }
    }

    HistoryAvailability availability() {
        if ((writeFailed && indexState == HistoryAvailability.READY)
            || (indexState == HistoryAvailability.UNAVAILABLE && !profiles.isEmpty())) {
            return HistoryAvailability.PARTIAL;
        }
        return indexState;
    }

    Set<UUID> uuids() {
        return profiles.keySet();
    }

    Summary summary(UUID uuid) {
        StoredProfile profile = profiles.get(uuid);
        return profile == null ? null : new Summary(profile.name(), view(uuid, profile.latest()),
            profile.lastJoinedAt(), profile.lastDisconnectedAt());
    }

    Timeline timeline(UUID uuid) throws IOException {
        StoredHistory history = read(uuid);
        return new Timeline(history.firstTrackedJoinAt(), history.truncated(),
            history.sessions().stream().map(session -> view(uuid, session)).toList());
    }

    // The listener is the sole writer. Readers see either the old file or the full replacement.
    void start(UUID uuid, String name, long at, Start start) throws IOException {
        activeSessions.remove(uuid);
        StoredHistory history = read(uuid);
        List<StoredSession> sessions = new ArrayList<>(history.sessions());
        if (!sessions.isEmpty() && sessions.getFirst().end() == End.ACTIVE) {
            sessions.set(0, sessions.getFirst().close(End.INTERRUPTED, null));
        }
        UUID sessionId = UUID.randomUUID();
        sessions.addFirst(new StoredSession(at, start, End.ACTIVE, null, sessionId));
        boolean truncated = history.truncated();
        if (sessions.size() > SESSION_LIMIT) {
            sessions.removeLast();
            truncated = true;
        }
        Long firstJoinedAt = history.firstTrackedJoinAt();
        if (firstJoinedAt == null && start == Start.JOIN) {
            firstJoinedAt = at;
        }
        String cleanName = displayName(name);
        save(uuid, new StoredHistory(FILE_VERSION, cleanName == null ? history.name() : cleanName, firstJoinedAt,
            truncated, sessions));
        activeSessions.put(uuid, sessionId);
    }

    void finish(UUID uuid, long at, End end) throws IOException {
        UUID sessionId = activeSessions.remove(uuid);
        if (sessionId == null) {
            return;
        }
        StoredHistory history = read(uuid);
        if (history.sessions().isEmpty() || !sessionId.equals(history.sessions().getFirst().id())) {
            throw new IOException("Active player history is missing.");
        }
        List<StoredSession> sessions = new ArrayList<>(history.sessions());
        sessions.set(0, sessions.getFirst().close(end, at));
        save(uuid, new StoredHistory(FILE_VERSION, history.name(), history.firstTrackedJoinAt(), history.truncated(), sessions));
    }

    void markWriteFailure() {
        writeFailed = true;
    }

    private StoredHistory read(UUID uuid) throws IOException {
        Path file = directory.resolve(uuid + ".json");
        try {
            var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.size() > MAX_FILE_BYTES) {
                throw new IOException("Unsupported player history file.");
            }
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = input.readNBytes(MAX_FILE_BYTES + 1);
                if (bytes.length > MAX_FILE_BYTES) {
                    throw new IOException("Player history file exceeds size limit.");
                }
                StoredHistory history = GSON.fromJson(new String(bytes, StandardCharsets.UTF_8), StoredHistory.class);
                if (history == null) {
                    throw new IOException("Missing player history data.");
                }
                return history;
            }
        } catch (NoSuchFileException exception) {
            return EMPTY;
        } catch (RuntimeException exception) {
            throw new IOException("Invalid player history data.", exception);
        }
    }

    private void save(UUID uuid, StoredHistory history) throws IOException {
        Files.createDirectories(directory);
        Path file = directory.resolve(uuid + ".json");
        Path temporary = Files.createTempFile(directory, ".session-", ".tmp");
        try {
            var bytes = ByteBuffer.wrap(GSON.toJson(history).getBytes(StandardCharsets.UTF_8));
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                while (bytes.hasRemaining()) {
                    channel.write(bytes);
                }
                channel.force(true);
            }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            profiles.put(uuid, summarize(history));
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static StoredProfile summarize(StoredHistory history) {
        // Summarize at index/write time. Listing a page never opens player-history files.
        Long joined = null;
        Long disconnected = null;
        for (var session : history.sessions()) { // newest session first
            if (joined == null && session.start() == Start.JOIN) joined = session.at();
            if (disconnected == null && session.end() == End.QUIT) disconnected = session.endedAt();
            if (joined != null && disconnected != null) break;
        }
        return new StoredProfile(history.name(), history.sessions().getFirst(), joined, disconnected);
    }

    private Session view(UUID uuid, StoredSession session) {
        End end = session.end() == End.ACTIVE && !session.id().equals(activeSessions.get(uuid))
            ? End.INTERRUPTED : session.end();
        return new Session(session.at(), session.start(), end, session.endedAt());
    }

    public static String displayName(String name) {
        if (name == null || name.isBlank() || name.codePoints().anyMatch(Character::isISOControl)) {
            return null;
        }
        return name.substring(0, Math.min(64, name.length()));
    }

    public enum Start { JOIN, OBSERVED }

    public enum End { ACTIVE, QUIT, SERVER_STOP, TRACKING_STOPPED, INTERRUPTED }

    public record Session(long at, Start start, End end, Long endedAt) {
    }

    public record Timeline(Long firstTrackedJoinAt, boolean truncated, List<Session> sessions) {
    }

    public record Summary(String name, Session latest, Long lastJoinedAt, Long lastDisconnectedAt) {
    }

    private record StoredProfile(String name, StoredSession latest, Long lastJoinedAt, Long lastDisconnectedAt) {
    }

    private record StoredSession(long at, Start start, End end, Long endedAt, UUID id) {
        StoredSession {
            boolean active = end == End.ACTIVE;
            boolean hasEnd = !active && end != End.INTERRUPTED;
            if (at <= 0 || start == null || end == null || active != (id != null)
                || hasEnd != (endedAt != null) || (hasEnd && endedAt <= 0)) {
                throw new IllegalArgumentException("Invalid stored session.");
            }
        }

        StoredSession close(End end, Long endedAt) {
            return new StoredSession(at, start, end, endedAt, null);
        }
    }

    private record StoredHistory(int version, String name, Long firstTrackedJoinAt, boolean truncated,
                                 List<StoredSession> sessions) {
        StoredHistory {
            if (version != FILE_VERSION || sessions == null || sessions.size() > SESSION_LIMIT
                || (firstTrackedJoinAt != null && firstTrackedJoinAt <= 0)) {
                throw new IllegalArgumentException("Invalid history version or session list.");
            }
            name = displayName(name);
            for (int index = 0; index < sessions.size(); index++) {
                var session = sessions.get(index);
                if (session == null || (index > 0 && session.end() == End.ACTIVE)) {
                    throw new IllegalArgumentException("Invalid history session order.");
                }
            }
            sessions = List.copyOf(sessions);
        }
    }
}
