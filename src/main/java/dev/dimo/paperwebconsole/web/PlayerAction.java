package dev.dimo.paperwebconsole.web;

import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

record PlayerAction(Type type, String name, UUID uuid, Boolean enabled) {
    static final int MAX_BODY_BYTES = 512;
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern UUID_TEXT = Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

    static PlayerAction parse(String body) {
        Map<String, JsonPrimitive> fields = readFields(body);
        Type type = switch (string(fields, "action")) {
            case "whitelist-add" -> Type.WHITELIST_ADD;
            case "whitelist-remove" -> Type.WHITELIST_REMOVE;
            case "whitelist-set" -> Type.WHITELIST_SET;
            case "ban" -> Type.BAN;
            case "unban" -> Type.UNBAN;
            case "kick" -> Type.KICK;
            default -> throw new IllegalArgumentException("Unknown player management action.");
        };
        if (fields.size() != 2) {
            throw new IllegalArgumentException("Supply exactly one value for the selected action.");
        }
        return switch (type) {
            case WHITELIST_SET -> {
                JsonPrimitive enabled = fields.get("enabled");
                if (enabled == null || !enabled.isBoolean()) {
                    throw new IllegalArgumentException("Set enabled to true or false.");
                }
                yield new PlayerAction(type, null, null, enabled.getAsBoolean());
            }
            case WHITELIST_REMOVE, UNBAN, KICK -> new PlayerAction(type, null, uuid(string(fields, "uuid")), null);
            case WHITELIST_ADD, BAN -> {
                if (fields.containsKey("uuid")) {
                    yield new PlayerAction(type, null, uuid(string(fields, "uuid")), null);
                }
                String name = string(fields, "name");
                if (!isUsername(name)) {
                    throw new IllegalArgumentException("Enter a username of 1–16 letters, digits, or underscores.");
                }
                yield new PlayerAction(type, name, null, null);
            }
        };
    }

    static boolean isUsername(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    static int pageNumber(String value) {
        if (value == null) {
            return 1;
        }
        try {
            int page = Integer.parseInt(value);
            if (page > 0 && value.length() <= 10) {
                return page;
            }
        } catch (NumberFormatException ignored) {
            // Return the same validation error for all invalid page values.
        }
        throw new IllegalArgumentException("Page numbers must be positive integers.");
    }

    private static Map<String, JsonPrimitive> readFields(String body) {
        Map<String, JsonPrimitive> fields = new HashMap<>();
        try (JsonReader reader = new JsonReader(new StringReader(body))) {
            reader.setStrictness(Strictness.STRICT);
            reader.beginObject();
            while (reader.hasNext()) {
                String key = reader.nextName();
                JsonPrimitive value = switch (reader.peek()) {
                    case STRING -> new JsonPrimitive(reader.nextString());
                    case BOOLEAN -> new JsonPrimitive(reader.nextBoolean());
                    default -> throw new IllegalArgumentException("Each field must be a string or a boolean.");
                };
                if (fields.putIfAbsent(key, value) != null) {
                    throw new IllegalArgumentException("Duplicate request fields are invalid.");
                }
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IllegalArgumentException("Supply one JSON object.");
            }
        } catch (IOException | IllegalStateException exception) {
            throw new IllegalArgumentException("Malformed player management JSON.");
        }
        return fields;
    }

    private static String string(Map<String, JsonPrimitive> fields, String field) {
        JsonPrimitive value = fields.get(field);
        if (value == null || !value.isString()) {
            throw new IllegalArgumentException("Supply a string for " + field + ".");
        }
        return value.getAsString();
    }

    static UUID uuid(String value) {
        if (!UUID_TEXT.matcher(value).matches()) {
            throw new IllegalArgumentException("Select a profile with a valid UUID.");
        }
        return UUID.fromString(value);
    }

    enum Type {
        WHITELIST_ADD,
        WHITELIST_REMOVE,
        WHITELIST_SET,
        BAN,
        UNBAN,
        KICK
    }
}
