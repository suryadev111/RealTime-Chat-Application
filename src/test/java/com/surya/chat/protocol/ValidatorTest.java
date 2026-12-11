package com.surya.chat.protocol;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ValidatorTest {

    private final Validator validator = new Validator();

    @Test
    void validatesUsernameBoundariesAndCharacters() throws Exception {
        assertEquals("abc", validator.validateUsername("abc"));
        assertEquals("a".repeat(30), validator.validateUsername("a".repeat(30)));
        assertEquals("user_1.name-2", validator.validateUsername("user_1.name-2"));

        assertThrows(ProtocolException.class, () -> validator.validateUsername("ab"));
        assertThrows(ProtocolException.class, () -> validator.validateUsername("a".repeat(31)));
        assertThrows(ProtocolException.class, () -> validator.validateUsername("bad user"));
        assertThrows(ProtocolException.class, () -> validator.validateUsername("alice😀"));
    }

    @Test
    void validatesPasswordLengthAnd72Utf8ByteLimit() throws Exception {
        assertEquals("12345678", validator.validatePassword("12345678"));
        assertEquals("p".repeat(72), validator.validatePassword("p".repeat(72)));
        // 18 emoji = 18 chars, 72 UTF-8 bytes -> allowed
        assertEquals("😀".repeat(18), validator.validatePassword("😀".repeat(18)));

        assertThrows(ProtocolException.class, () -> validator.validatePassword("1234567"));
        assertThrows(ProtocolException.class, () -> validator.validatePassword("p".repeat(73)));
        // 71 ASCII + 1 two-byte char ('é') = 72 chars, 73 UTF-8 bytes -> rejected
        assertThrows(ProtocolException.class, () -> validator.validatePassword("a".repeat(71) + "é"));
        // 19 emoji = 19 chars, 76 UTF-8 bytes -> rejected
        assertThrows(ProtocolException.class, () -> validator.validatePassword("😀".repeat(19)));
    }

    @Test
    void validatesGroupNameAndConversation() throws Exception {
        assertEquals("dev team_1.0-a", validator.validateGroupName("dev team_1.0-a"));
        assertEquals("g".repeat(50), validator.validateGroupName("g".repeat(50)));

        assertThrows(ProtocolException.class, () -> validator.validateGroupName("ab"));
        assertThrows(ProtocolException.class, () -> validator.validateGroupName("   "));
        assertThrows(ProtocolException.class, () -> validator.validateGroupName("g".repeat(51)));
        assertThrows(ProtocolException.class, () -> validator.validateGroupName("bad/group"));

        assertEquals("user:alice", validator.validateConversation("user:alice"));
        assertEquals("group:dev team", validator.validateConversation("group:dev team"));
        assertThrows(ProtocolException.class, () -> validator.validateConversation("room:team"));
        assertThrows(ProtocolException.class, () -> validator.validateConversation("user:ab"));
    }

    @Test
    void validatesMessageTextEmojiControlCharsAndHistoryLimit() throws Exception {
        assertEquals("hello\n\tworld 😀", validator.validateMessageText("  hello\n\tworld 😀  "));
        assertEquals("x".repeat(4000), validator.validateMessageText("x".repeat(4000)));

        assertThrows(ProtocolException.class, () -> validator.validateMessageText("   "));
        assertThrows(ProtocolException.class, () -> validator.validateMessageText("x".repeat(4001)));
        assertThrows(ProtocolException.class, () -> validator.validateMessageText("bad\u0007bell"));
        assertThrows(ProtocolException.class, () -> validator.validateMessageText("bad\u0000null"));

        assertEquals(1, validator.validateHistoryLimit(1));
        assertEquals(200, validator.validateHistoryLimit(200));
        assertThrows(ProtocolException.class, () -> validator.validateHistoryLimit(0));
        assertThrows(ProtocolException.class, () -> validator.validateHistoryLimit(201));

        assertNull(validator.validateClientMsgId(null));
        String uuid = UUID.randomUUID().toString();
        assertEquals(uuid, validator.validateClientMsgId(uuid));
        assertThrows(ProtocolException.class, () -> validator.validateClientMsgId("not-a-uuid"));
    }
}
