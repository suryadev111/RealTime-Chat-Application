package com.surya.chat.protocol;

import com.surya.chat.protocol.ProtocolParser.ParsedCommand;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ProtocolParserTest {

    @Test
    void parsesRegisterAndLogin() throws ProtocolException {
        ParsedCommand reg = ProtocolParser.parse("REGISTER|alice|secret123");
        assertEquals(Commands.REGISTER, reg.command());
        assertArrayEquals(new String[]{"alice", "secret123"}, reg.args());

        ParsedCommand login = ProtocolParser.parse("LOGIN|alice|secret123\r");
        assertEquals(Commands.LOGIN, login.command());
        assertArrayEquals(new String[]{"alice", "secret123"}, login.args());
    }

    @Test
    void preservesPipesAndEscapedNewlinesInMessageText() throws ProtocolException {
        ParsedCommand msg = ProtocolParser.parse("MSG|bob|hello | world\\nline2\\\\tail");
        assertEquals(Commands.MSG, msg.command());
        assertEquals("bob", msg.args()[0]);
        assertEquals("hello | world\nline2\\tail", msg.args()[1]);

        String escaped = ProtocolParser.escapeText("a\\b\nc");
        assertEquals("a\\\\b\\nc", escaped);
        assertEquals("a\\b\nc", ProtocolParser.unescapeText(escaped));
    }

    @Test
    void parsesGroupAndHistoryCommands() throws ProtocolException {
        ParsedCommand groupMsg = ProtocolParser.parse("GROUP_MSG|team|a|b|c");
        assertEquals(Commands.GROUP_MSG, groupMsg.command());
        assertArrayEquals(new String[]{"team", "a|b|c"}, groupMsg.args());

        ParsedCommand history = ProtocolParser.parse("HISTORY|bob|25");
        assertEquals(Commands.HISTORY, history.command());
        assertArrayEquals(new String[]{"bob", "25"}, history.args());

        ParsedCommand groups = ProtocolParser.parse("GROUPS");
        assertEquals(Commands.GROUPS, groups.command());
        assertEquals(0, groups.args().length);

        ParsedCommand allUsers = ProtocolParser.parse("ALL_USERS");
        assertEquals(Commands.ALL_USERS, allUsers.command());
        assertEquals(0, allUsers.args().length);
    }

    @Test
    void rejectsMalformedCommands() {
        assertThrows(ProtocolException.class, () -> ProtocolParser.parse(""));
        assertThrows(ProtocolException.class, () -> ProtocolParser.parse("UNKNOWN|a"));
        assertThrows(ProtocolException.class, () -> ProtocolParser.parse("MSG|bob|"));
        assertThrows(ProtocolException.class, () -> ProtocolParser.parse("REGISTER|bad user|pass"));
        assertThrows(ProtocolException.class, () -> ProtocolParser.parse("HISTORY|bob|abc"));
        assertThrows(ProtocolException.class, () -> ProtocolParser.parse("HISTORY|bob|500"));
        assertThrows(ProtocolException.class, () -> ProtocolParser.parse("USERS|extra"));
        assertThrows(ProtocolException.class, () -> ProtocolParser.parse("GROUPS|extra"));
    }
}
