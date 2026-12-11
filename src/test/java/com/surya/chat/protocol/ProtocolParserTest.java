package com.surya.chat.protocol;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.protocol.ProtocolParser.ParsedCommand;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ProtocolParserTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void parsesHelloRegisterAndLogin() throws Exception {
        ParsedCommand hello = ProtocolParser.parse(
                "{\"id\":\"1\",\"type\":\"HELLO\",\"protocol\":2,\"client\":\"javafx\"}");
        assertEquals("1", hello.id());
        assertEquals(Commands.HELLO, hello.type());
        assertEquals(2, hello.protocol());
        assertEquals("javafx", hello.client());

        ParsedCommand reg = ProtocolParser.parse(
                "{\"id\":\"2\",\"type\":\"REGISTER\",\"username\":\"alice\",\"password\":\"secret123\"}");
        assertEquals("2", reg.id());
        assertEquals(Commands.REGISTER, reg.type());
        assertEquals("alice", reg.username());
        assertEquals("secret123", reg.password());

        ParsedCommand login = ProtocolParser.parse(
                "{\"id\":\"3\",\"type\":\"LOGIN\",\"username\":\"alice\",\"password\":\"secret123\"}\r");
        assertEquals("3", login.id());
        assertEquals(Commands.LOGIN, login.type());
        assertEquals("alice", login.username());
        assertEquals("secret123", login.password());
    }

    @Test
    void preservesQuotesPipesBackslashesNewlinesAndEmojiInMessageText() throws Exception {
        String rawText = "hello \"world\" | a\\b\nline2 😀🎉";
        String json = MAPPER.writeValueAsString(Map.of(
                "id", "10",
                "type", "SEND_MESSAGE",
                "conversation", "user:bob",
                "text", rawText,
                "clientMsgId", "550e8400-e29b-41d4-a716-446655440000"
        ));

        ParsedCommand msg = ProtocolParser.parse(json);
        assertEquals("10", msg.id());
        assertEquals(Commands.SEND_MESSAGE, msg.type());
        assertEquals("user:bob", msg.conversation());
        assertEquals(rawText, msg.text());
        assertEquals("550e8400-e29b-41d4-a716-446655440000", msg.clientMsgId());
    }

    @Test
    void parsesGroupHistoryAndListCommands() throws Exception {
        ParsedCommand history = ProtocolParser.parse(
                "{\"id\":\"4\",\"type\":\"HISTORY\",\"conversation\":\"group:team\",\"limit\":25}");
        assertEquals(Commands.HISTORY, history.type());
        assertEquals("group:team", history.conversation());
        assertEquals(25, history.limit());

        ParsedCommand create = ProtocolParser.parse(
                "{\"id\":\"5\",\"type\":\"GROUP_CREATE\",\"name\":\"team\"}");
        assertEquals(Commands.GROUP_CREATE, create.type());
        assertEquals("team", create.groupName());

        ParsedCommand groups = ProtocolParser.parse("{\"id\":\"6\",\"type\":\"GROUPS\"}");
        assertEquals(Commands.GROUPS, groups.type());

        ParsedCommand allUsers = ProtocolParser.parse("{\"id\":\"7\",\"type\":\"ALL_USERS\"}");
        assertEquals(Commands.ALL_USERS, allUsers.type());

        ParsedCommand ping = ProtocolParser.parse("{\"id\":\"8\",\"type\":\"PING\"}");
        assertEquals(Commands.PING, ping.type());
    }

    @Test
    void rejectsMalformedUnknownMissingAndOversizedLines() {
        ProtocolException empty = assertThrows(ProtocolException.class, () -> ProtocolParser.parse(""));
        assertEquals(ErrorCodes.BAD_REQUEST, empty.getErrorCode());

        ProtocolException badJson = assertThrows(ProtocolException.class, () -> ProtocolParser.parse("{not-json"));
        assertEquals(ErrorCodes.BAD_REQUEST, badJson.getErrorCode());

        ProtocolException unknown = assertThrows(ProtocolException.class, () -> ProtocolParser.parse(
                "{\"id\":\"1\",\"type\":\"UNKNOWN\"}"));
        assertEquals(ErrorCodes.BAD_REQUEST, unknown.getErrorCode());

        ProtocolException missingId = assertThrows(ProtocolException.class, () -> ProtocolParser.parse(
                "{\"type\":\"USERS\"}"));
        assertEquals(ErrorCodes.BAD_REQUEST, missingId.getErrorCode());

        ProtocolException missingText = assertThrows(ProtocolException.class, () -> ProtocolParser.parse(
                "{\"id\":\"2\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"\"}"));
        assertEquals(ErrorCodes.BAD_REQUEST, missingText.getErrorCode());

        ProtocolException badUser = assertThrows(ProtocolException.class, () -> ProtocolParser.parse(
                "{\"id\":\"3\",\"type\":\"REGISTER\",\"username\":\"bad user\",\"password\":\"pass1234\"}"));
        assertEquals(ErrorCodes.BAD_REQUEST, badUser.getErrorCode());

        ProtocolException badLimit = assertThrows(ProtocolException.class, () -> ProtocolParser.parse(
                "{\"id\":\"4\",\"type\":\"HISTORY\",\"conversation\":\"user:bob\",\"limit\":500}"));
        assertEquals(ErrorCodes.BAD_REQUEST, badLimit.getErrorCode());

        ProtocolException numberForString = assertThrows(ProtocolException.class, () -> ProtocolParser.parse(
                "{\"id\":\"5\",\"type\":\"REGISTER\",\"username\":12345,\"password\":\"pass1234\"}"));
        assertEquals(ErrorCodes.BAD_REQUEST, numberForString.getErrorCode());

        ProtocolException badUuid = assertThrows(ProtocolException.class, () -> ProtocolParser.parse(
                "{\"id\":\"6\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"hi\",\"clientMsgId\":\"bad-uuid\"}"));
        assertEquals(ErrorCodes.BAD_REQUEST, badUuid.getErrorCode());

        String oversized = "{\"id\":\"9\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\""
                + "x".repeat(Commands.MAX_LINE_BYTES + 100) + "\"}";
        ProtocolException tooLong = assertThrows(ProtocolException.class, () -> ProtocolParser.parse(oversized));
        assertEquals(ErrorCodes.TOO_LONG, tooLong.getErrorCode());
    }
}
