package com.surya.chat.client.net;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerMessageParserTest {

    @Test
    void parsesOkAndErrorPreservingPipes() {
        ServerMessage ok = ServerMessageParser.parse("OK|Logged in | ready");
        ServerMessage.Ok okMsg = assertInstanceOf(ServerMessage.Ok.class, ok);
        assertEquals("Logged in | ready", okMsg.message());

        ServerMessage err = ServerMessageParser.parse("ERROR|Invalid | credentials\r");
        ServerMessage.Error errMsg = assertInstanceOf(ServerMessage.Error.class, err);
        assertEquals("Invalid | credentials", errMsg.reason());
    }

    @Test
    void parsesDirectMessageWithPipesAndEscapedNewlines() {
        ServerMessage msg = ServerMessageParser.parse(
                "MSG|alice|a | b\\nline2\\\\tail|2026-12-05T12:21:04.608024800Z"
        );
        ServerMessage.DirectMessage dm = assertInstanceOf(ServerMessage.DirectMessage.class, msg);
        assertEquals("alice", dm.fromUser());
        assertEquals("a | b\nline2\\tail", dm.text());
        assertEquals(Instant.parse("2026-12-05T12:21:04.608024800Z"), dm.timestamp());
    }

    @Test
    void parsesGroupMessageAndHistoryWithPipes() {
        ServerMessage gm = ServerMessageParser.parse(
                "GROUP_MSG|team|bob|x|y|z|2026-12-05T12:21:54Z"
        );
        ServerMessage.GroupMessage groupMsg = assertInstanceOf(ServerMessage.GroupMessage.class, gm);
        assertEquals("team", groupMsg.group());
        assertEquals("bob", groupMsg.fromUser());
        assertEquals("x|y|z", groupMsg.text());
        assertEquals(Instant.parse("2026-12-05T12:21:54Z"), groupMsg.timestamp());

        ServerMessage hist = ServerMessageParser.parse(
                "HISTORY|alice|past | msg|2026-12-05T10:00:00Z"
        );
        ServerMessage.History historyMsg = assertInstanceOf(ServerMessage.History.class, hist);
        assertEquals("alice", historyMsg.sender());
        assertEquals("past | msg", historyMsg.text());
        assertEquals(Instant.parse("2026-12-05T10:00:00Z"), historyMsg.timestamp());
    }

    @Test
    void parsesStatusAndUsers() {
        ServerMessage online = ServerMessageParser.parse("STATUS|bob|ONLINE");
        ServerMessage.Status on = assertInstanceOf(ServerMessage.Status.class, online);
        assertEquals("bob", on.username());
        assertTrue(on.online());

        ServerMessage offline = ServerMessageParser.parse("STATUS|bob|OFFLINE");
        ServerMessage.Status off = assertInstanceOf(ServerMessage.Status.class, offline);
        assertEquals("bob", off.username());
        assertFalse(off.online());

        ServerMessage users = ServerMessageParser.parse("USERS|alice,bob,surya");
        ServerMessage.Users u = assertInstanceOf(ServerMessage.Users.class, users);
        assertEquals(List.of("alice", "bob", "surya"), u.usernames());

        ServerMessage emptyUsers = ServerMessageParser.parse("USERS|");
        ServerMessage.Users empty = assertInstanceOf(ServerMessage.Users.class, emptyUsers);
        assertTrue(empty.usernames().isEmpty());

        ServerMessage groups = ServerMessageParser.parse("GROUPS|team,project");
        ServerMessage.Groups g = assertInstanceOf(ServerMessage.Groups.class, groups);
        assertEquals(List.of("team", "project"), g.groups());

        ServerMessage emptyGroups = ServerMessageParser.parse("GROUPS|");
        ServerMessage.Groups eg = assertInstanceOf(ServerMessage.Groups.class, emptyGroups);
        assertTrue(eg.groups().isEmpty());

        ServerMessage allUsers = ServerMessageParser.parse("ALL_USERS|alice,bob");
        ServerMessage.AllUsers au = assertInstanceOf(ServerMessage.AllUsers.class, allUsers);
        assertEquals(List.of("alice", "bob"), au.usernames());
    }

    @Test
    void rejectsMalformedLines() {
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse(null));
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse("   "));
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse("UNKNOWN|foo"));
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse("OK"));
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse("ERROR|"));
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse("MSG|alice|hello"));
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse("MSG|alice|hello|not-a-timestamp"));
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse("GROUP_MSG|team|hello|2026-12-05T10:00:00Z"));
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse("STATUS|bob|AWAY"));
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse("USERS"));
        assertThrows(IllegalArgumentException.class, () -> ServerMessageParser.parse("GROUPS"));
    }
}
