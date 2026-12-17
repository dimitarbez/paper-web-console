package dev.dimo.paperwebconsole.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PlayerActionTest {
    private static final UUID PROFILE = UUID.fromString("af0fb936-2737-4f03-9f27-07d617bc1702");

    @Test
    void parsesEachPlayerAction() {
        assertEquals(new PlayerAction(PlayerAction.Type.WHITELIST_ADD, "Test_Player", null, null),
            PlayerAction.parse("""
                {"name":"Test_Player","action":"whitelist-add"}
                """));

        assertEquals(new PlayerAction(PlayerAction.Type.BAN, "Test_Player", null, null),
            PlayerAction.parse("""
                {"action":"ban","name":"Test_Player"}
                """));

        assertProfileAction("whitelist-add", PlayerAction.Type.WHITELIST_ADD);
        assertProfileAction("whitelist-remove", PlayerAction.Type.WHITELIST_REMOVE);
        assertProfileAction("ban", PlayerAction.Type.BAN);
        assertProfileAction("unban", PlayerAction.Type.UNBAN);
        assertProfileAction("kick", PlayerAction.Type.KICK);
    }

    @Test
    void requiresAnExplicitBooleanForTheSwitch() {
        assertEquals(new PlayerAction(PlayerAction.Type.WHITELIST_SET, null, null, true),
            PlayerAction.parse("""
                {"action":"whitelist-set","enabled":true}
                """));
        assertEquals(new PlayerAction(PlayerAction.Type.WHITELIST_SET, null, null, false),
            PlayerAction.parse("""
                {"action":"whitelist-set","enabled":false}
                """));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "[]",
        "{\"action\":\"ban\",\"name\":\"Test Player\"}",
        "{\"action\":\"ban\",\"name\":\"TooLongForMinecraft\"}",
        "{\"action\":\"ban\",\"name\":17}",
        "{\"action\":\"ban\",\"name\":null}",
        "{\"action\":\"ban\",\"uuid\":\"1-2-3-4-5\"}",
        "{\"action\":\"ban\",\"uuid\":\"af0fb936-2737-4f03-9f27-07d617bc1702\",\"name\":\"Test_Player\"}",
        "{\"action\":\"ban\",\"name\":\"One\",\"name\":\"Two\"}",
        "{\"action\":\"whitelist-set\",\"enabled\":\"true\"}",
        "{\"action\":\"whitelist-set\",\"enabled\":1}",
        "{\"action\":\"whitelist-set\"}",
        "{\"action\":\"unban\",\"name\":\"Test_Player\"}",
        "{\"action\":\"kick\",\"name\":\"Test_Player\"}",
        "{\"action\":\"kick\",\"uuid\":\"af0fb936-2737-4f03-9f27-07d617bc1702\",\"reason\":\"custom\"}",
        "{\"action\":\"unknown\",\"name\":\"Test_Player\"}",
        "{action:'ban',name:'Test_Player'}",
        "{\"action\":\"ban\",\"name\":\"Test_Player\"} {}"
    })
    void rejectsInvalidOrAmbiguousActions(String body) {
        assertThrows(IllegalArgumentException.class, () -> PlayerAction.parse(body));
    }

    @Test
    void defaultsToFirstPageAndAcceptsPositivePageNumbers() {
        assertEquals(1, PlayerAction.pageNumber(null));
        assertEquals(12, PlayerAction.pageNumber("12"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "0", "-1", "1.5", "2147483648"})
    void rejectsInvalidPageNumbers(String value) {
        assertThrows(IllegalArgumentException.class, () -> PlayerAction.pageNumber(value));
    }

    private static void assertProfileAction(String action, PlayerAction.Type type) {
        assertEquals(new PlayerAction(type, null, PROFILE, null),
            PlayerAction.parse("""
                {"action":"%s","uuid":"%s"}
                """.formatted(action, PROFILE)));
    }
}
