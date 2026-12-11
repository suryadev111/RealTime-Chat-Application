package com.surya.chat.client.net;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerMessageParserTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void parsesSuccessAndErrorReplies() {
        ServerMessage ok = ServerMessageParser.parse("{\"id\":\"1\",\"ok\":true,\"protocol\":2}");
        ServerMessage.Reply okReply = assertInstanceOf(ServerMessage.Reply.class, ok);
        assertEquals("1", okReply.id());
        assertTrue(okReply.ok());
        assertEquals(2, okReply.protocol());

        ServerMessage err = ServerMessageParser.parse(
                "{\"id\":\"2\",\"ok\":false,\"error\":\"INVALID_CREDENTIALS\",\"message\":\"Invalid username or password\"}\r");
        ServerMessage.Reply errReply = assertInstanceOf(ServerMessage.Reply.class, err);
        assertEquals("2", errReply.id());
        assertFalse(errReply.ok());
        assertEquals("INVALID_CREDENTIALS", errReply.error());
        assertEquals("Invalid username or password", errReply.message());
    }

    @Test
    void parsesMessageEventsWithQuotesPipesBackslashesNewlinesAndEmoji() throws Exception {
        String text = "a \"quote\" | b\\c\nline2 😀";
        String json = MAPPER.writeValueAsString(Map.of(
                "event", "MESSAGE",
                "messageId", 42,
                "conversation", "user:alice",
                "from", "alice",
                "text", text,
                "sentAt", "2026-12-05T12:21:04.608024800Z"
        ));
        ServerMessage msg = ServerMessageParser.parse(json);
        ServerMessage.MessageEvent evt = assertInstanceOf(ServerMessage.MessageEvent.class, msg);
        assertEquals(42L, evt.messageId());
        assertEquals("user:alice", evt.conversation());
        assertEquals("alice", evt.from());
        assertEquals(text, evt.text());
        assertEquals(Instant.parse("2026-12-05T12:21:04.608024800Z"), evt.sentAt());

        String groupJson = MAPPER.writeValueAsString(Map.of(
                "event", "MESSAGE",
                "messageId", 43,
                "conversation", "group:team",
                "from", "bob",
                "text", "x|y|z",
                "sentAt", "2026-12-05T12:21:54Z"
        ));
        ServerMessage.MessageEvent grpEvt = assertInstanceOf(ServerMessage.MessageEvent.class, ServerMessageParser.parse(groupJson));
        assertEquals("group:team", grpEvt.conversation());
        assertEquals("bob", grpEvt.from());
        assertEquals("x|y|z", grpEvt.text());
    }

    @Test
    void parsesHistoryUsersGroupsAndStatus() {
        ServerMessage hist = ServerMessageParser.parse(
                "{\"id\":\"5\",\"ok\":true,\"messages\":[{\"messageId\":10,\"from\":\"alice\",\"text\":\"past | msg\",\"sentAt\":\"2026-12-05T10:00:00Z\"}]}");
        ServerMessage.Reply histReply = assertInstanceOf(ServerMessage.Reply.class, hist);
        assertEquals(1, histReply.messages().size());
        assertEquals(10L, histReply.messages().get(0).messageId());
        assertEquals("alice", histReply.messages().get(0).from());
        assertEquals("past | msg", histReply.messages().get(0).text());
        assertEquals(Instant.parse("2026-12-05T10:00:00Z"), histReply.messages().get(0).sentAt());

        ServerMessage users = ServerMessageParser.parse("{\"id\":\"6\",\"ok\":true,\"users\":[\"alice\",\"bob\"]}");
        assertEquals(List.of("alice", "bob"), assertInstanceOf(ServerMessage.Reply.class, users).users());

        ServerMessage groups = ServerMessageParser.parse("{\"id\":\"7\",\"ok\":true,\"groups\":[\"team\",\"project\"]}");
        assertEquals(List.of("team", "project"), assertInstanceOf(ServerMessage.Reply.class, groups).groups());

        ServerMessage on = ServerMessageParser.parse("{\"event\":\"STATUS\",\"user\":\"bob\",\"online\":true}");
        ServerMessage.StatusEvent onEvt = assertInstanceOf(ServerMessage.StatusEvent.class, on);
        assertEquals("bob", onEvt.user());
        assertTrue(onEvt.online());

        ServerMessage off = ServerMessageParser.parse("{\"event\":\"STATUS\",\"user\":\"bob\",\"online\":false}");
        ServerMessage.StatusEvent offEvt = assertInstanceOf(ServerMessage.StatusEvent.class, off);
        assertEquals("bob", offEvt.user());
        assertFalse(offEvt.online());
    }

    @Test
    void rejectsMalformedLines() {
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse(null));
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse("   "));
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse("{bad-json"));
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse("{\"event\":\"UNKNOWN\"}"));
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse("{\"id\":\"1\"}"));
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse(
                "{\"event\":\"MESSAGE\",\"messageId\":1,\"conversation\":\"user:alice\",\"from\":\"alice\",\"text\":\"hi\",\"sentAt\":\"bad-ts\"}"));
    }
}
