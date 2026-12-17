package dev.dimo.paperwebconsole.player;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

public final class PaperPlayerRecords {
    private static final int MAX_NBT_BYTES = 8 * 1024 * 1024;
    private static final int MAX_TAG_DEPTH = 64;
    private static final int COMPOUND = 10;

    private PaperPlayerRecords() {
    }

    static Scan scan(Path directory, long now) {
        if (directory == null) {
            return new Scan(HistoryAvailability.UNAVAILABLE, Map.of());
        }
        Map<UUID, Metadata> records = new HashMap<>();
        boolean skipped = false;
        try (var files = Files.newDirectoryStream(directory, "*.dat")) {
            for (Path file : files) {
                if (Thread.currentThread().isInterrupted()) {
                    return new Scan(HistoryAvailability.PARTIAL, Map.copyOf(records));
                }
                UUID uuid = uuidFromFile(file, ".dat");
                if (uuid == null) {
                    continue;
                }
                try {
                    records.put(uuid, read(file, uuid, now));
                } catch (IOException exception) {
                    skipped = true;
                }
            }
        } catch (IOException | DirectoryIteratorException exception) {
            return new Scan(records.isEmpty() ? HistoryAvailability.UNAVAILABLE : HistoryAvailability.PARTIAL,
                Map.copyOf(records));
        }
        return new Scan(skipped ? HistoryAvailability.PARTIAL : HistoryAvailability.READY, Map.copyOf(records));
    }

    static Metadata read(Path file, UUID uuid, long now) throws IOException {
        var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.size() > MAX_NBT_BYTES) {
            throw new IOException("Unsupported player save file.");
        }
        var fields = new Fields();
        try (var raw = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
             var gzip = new GZIPInputStream(raw);
             var input = new DataInputStream(new BufferedInputStream(new LimitedInput(gzip)))) {
            if (input.readUnsignedByte() != COMPOUND) {
                throw new IOException("Expected an NBT compound.");
            }
            skipString(input);
            readCompound(input, fields, "", 0);
            if (input.read() != -1) {
                throw new IOException("Unexpected data after the player save.");
            }
        }
        UUID savedUuid = fields.uuid;
        if (savedUuid == null && fields.uuidMost != null && fields.uuidLeast != null) {
            savedUuid = new UUID(fields.uuidMost, fields.uuidLeast);
        }
        if (savedUuid != null && !uuid.equals(savedUuid)) {
            throw new IOException("Player save UUID does not match its filename.");
        }
        if (savedUuid == null && (!fields.position || !fields.dataVersion)) {
            throw new IOException("Player save has no recognizable player data.");
        }
        Long savedAt = validTime(fields.lastSeen, now);
        if (savedAt == null) {
            savedAt = validTime(fields.lastPlayed, now);
        }
        return new Metadata(fields.name, validTime(fields.firstPlayed, now), validTime(fields.lastLogin, now), savedAt,
            validTime(attributes.lastModifiedTime().toMillis(), now));
    }

    private static void readCompound(DataInputStream input, Fields fields, String section, int depth) throws IOException {
        int type;
        while ((type = input.readUnsignedByte()) != 0) {
            String key = input.readUTF();
            if (depth == 0 && type == COMPOUND && (key.equals("bukkit") || key.equals("Paper"))) {
                readCompound(input, fields, key, depth + 1);
            } else if (!fields.read(input, section, key, type)) {
                skipTag(input, type, depth + 1);
            }
        }
    }

    private static void skipTag(DataInputStream input, int type, int depth) throws IOException {
        if (depth > MAX_TAG_DEPTH) {
            throw new IOException("NBT nesting exceeds limit.");
        }
        switch (type) {
            case 1 -> input.skipNBytes(1);
            case 2 -> input.skipNBytes(2);
            case 3, 5 -> input.skipNBytes(4);
            case 4, 6 -> input.skipNBytes(8);
            case 7 -> input.skipNBytes(readLength(input));
            case 8 -> skipString(input);
            case 9 -> {
                int itemType = input.readUnsignedByte();
                int length = readLength(input);
                if (length > 0 && (itemType == 0 || itemType > 12)) {
                    throw new IOException("Invalid NBT list type.");
                }
                for (int index = 0; index < length; index++) {
                    skipTag(input, itemType, depth + 1);
                }
            }
            case COMPOUND -> {
                int itemType;
                while ((itemType = input.readUnsignedByte()) != 0) {
                    skipString(input);
                    skipTag(input, itemType, depth + 1);
                }
            }
            case 11 -> input.skipNBytes((long) readLength(input) * Integer.BYTES);
            case 12 -> input.skipNBytes((long) readLength(input) * Long.BYTES);
            default -> throw new IOException("Invalid NBT tag type.");
        }
    }

    private static int readLength(DataInputStream input) throws IOException {
        int length = input.readInt();
        if (length < 0 || length > MAX_NBT_BYTES) {
            throw new IOException("NBT collection exceeds limit.");
        }
        return length;
    }

    private static void skipString(DataInputStream input) throws IOException {
        input.skipNBytes(input.readUnsignedShort());
    }

    static UUID uuidFromFile(Path path, String extension) {
        String name = path.getFileName().toString();
        if (name.length() != 36 + extension.length() || !name.endsWith(extension)) {
            return null;
        }
        try {
            String value = name.substring(0, 36);
            UUID uuid = UUID.fromString(value);
            return uuid.toString().equals(value) ? uuid : null;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static Long validTime(long value, long now) {
        return value > 0 && value <= now ? value : null;
    }

    public record Metadata(String name, Long firstJoinedAt, Long lastLoginAt, Long savedAt, Long fileModifiedAt) {
    }

    record Scan(HistoryAvailability availability, Map<UUID, Metadata> players) {
    }

    private static final class Fields {
        String name;
        UUID uuid;
        Long uuidMost;
        Long uuidLeast;
        long firstPlayed;
        long lastPlayed;
        long lastLogin;
        long lastSeen;
        boolean dataVersion;
        boolean position;

        boolean read(DataInputStream input, String section, String key, int type) throws IOException {
            String path = section.isEmpty() ? key : section + "." + key;
            switch (path) {
                case "UUID" -> {
                    if (section.isEmpty() && type == 11 && readLength(input) == 4) {
                        long high = ((long) input.readInt() << 32) | Integer.toUnsignedLong(input.readInt());
                        long low = ((long) input.readInt() << 32) | Integer.toUnsignedLong(input.readInt());
                        uuid = new UUID(high, low);
                        return true;
                    }
                    throw new IOException("Invalid player UUID tag.");
                }
                case "DataVersion" -> dataVersion = section.isEmpty() && type == 3;
                case "Pos" -> position = section.isEmpty() && type == 9;
                case "UUIDMost", "UUIDLeast" -> {
                    if (section.isEmpty() && type == 4) {
                        long value = input.readLong();
                        if (key.equals("UUIDMost")) uuidMost = value;
                        else uuidLeast = value;
                        return true;
                    }
                }
                case "bukkit.lastKnownName" -> {
                    if (section.equals("bukkit") && type == 8) {
                        name = PlayerHistoryStore.displayName(input.readUTF());
                        return true;
                    }
                }
                case "bukkit.firstPlayed", "bukkit.lastPlayed", "Paper.LastLogin", "Paper.LastSeen" -> {
                    if (!section.isEmpty() && type == 4) {
                        long value = input.readLong();
                        switch (path) {
                            case "bukkit.firstPlayed" -> firstPlayed = value;
                            case "bukkit.lastPlayed" -> lastPlayed = value;
                            case "Paper.LastLogin" -> lastLogin = value;
                            case "Paper.LastSeen" -> lastSeen = value;
                        }
                        return true;
                    }
                }
            }
            return false;
        }
    }

    private static final class LimitedInput extends FilterInputStream {
        private int remaining = MAX_NBT_BYTES;

        LimitedInput(InputStream input) {
            super(input);
        }

        @Override
        public int read() throws IOException {
            int result = in.read();
            if (result >= 0 && --remaining < 0) {
                throw new IOException("Player save exceeds decompression limit.");
            }
            return result;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int read = in.read(buffer, offset, Math.min(length, remaining + 1));
            if (read > 0 && (remaining -= read) < 0) {
                throw new IOException("Player save exceeds decompression limit.");
            }
            return read;
        }

        @Override
        public long skip(long count) throws IOException {
            long skipped = in.skip(Math.min(count, (long) remaining + 1));
            if ((remaining -= (int) skipped) < 0) {
                throw new IOException("Player save exceeds decompression limit.");
            }
            return skipped;
        }
    }
}
