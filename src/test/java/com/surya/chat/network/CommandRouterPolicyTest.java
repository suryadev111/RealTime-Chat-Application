package com.surya.chat.network;

import com.surya.chat.network.CommandRouter.Policy;
import com.surya.chat.protocol.Commands;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class CommandRouterPolicyTest {

    @Test
    void everyCommandHasDeclaredPolicy() {
        List<String> allCommands = List.of(
                Commands.HELLO, Commands.PING, Commands.REGISTER, Commands.LOGIN, Commands.RESUME,
                Commands.LOGOUT, Commands.USERS, Commands.ALL_USERS, Commands.GROUPS, Commands.SET_PRIVACY,
                Commands.SEND_MESSAGE, Commands.EDIT_MESSAGE, Commands.DELETE_MESSAGE,
                Commands.MARK_DELIVERED, Commands.MARK_READ, Commands.TYPING, Commands.REACT, Commands.HISTORY,
                Commands.GROUP_CREATE, Commands.GROUP_JOIN, Commands.GROUP_JOIN_BY_CODE, Commands.GROUP_LEAVE,
                Commands.GROUP_MEMBERS, Commands.GROUP_PINS, Commands.GROUP_MUTE,
                Commands.GROUP_SET_ROLE, Commands.GROUP_ADD_MEMBER, Commands.GROUP_REMOVE_MEMBER,
                Commands.GROUP_INVITE_GET, Commands.GROUP_INVITE_REGENERATE, Commands.GROUP_PIN, Commands.GROUP_UPDATE_INFO,
                Commands.BLOCK_USER, Commands.UNBLOCK_USER, Commands.BLOCKED_LIST,
                Commands.SEARCH_USERS, Commands.SEARCH_MESSAGES,
                Commands.SET_CONVERSATION_SETTINGS, Commands.CONVERSATION_SETTINGS_LIST,
                Commands.CHANGE_PASSWORD, Commands.LOGOUT_OTHER_SESSIONS, Commands.SESSIONS_LIST,
                Commands.GET_PROFILE, Commands.UPDATE_PROFILE,
                Commands.GET_PREFERENCES, Commands.SET_PREFERENCES
        );
        for (String cmd : allCommands) {
            assertNotNull(CommandRouter.getPolicy(cmd), "Missing policy for " + cmd);
        }

        assertEquals(Policy.PUBLIC_AFTER_HELLO, CommandRouter.getPolicy(Commands.HELLO));
        assertEquals(Policy.PUBLIC_AFTER_HELLO, CommandRouter.getPolicy(Commands.PING));
        assertEquals(Policy.PUBLIC_AFTER_HELLO, CommandRouter.getPolicy(Commands.REGISTER));
        assertEquals(Policy.PUBLIC_AFTER_HELLO, CommandRouter.getPolicy(Commands.LOGIN));
        assertEquals(Policy.PUBLIC_AFTER_HELLO, CommandRouter.getPolicy(Commands.RESUME));

        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.LOGOUT));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.USERS));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.GROUPS));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.GROUP_CREATE));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.GROUP_JOIN));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.GROUP_JOIN_BY_CODE));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.SET_PRIVACY));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.BLOCK_USER));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.UNBLOCK_USER));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.BLOCKED_LIST));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.SEARCH_USERS));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.SET_CONVERSATION_SETTINGS));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.CONVERSATION_SETTINGS_LIST));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.CHANGE_PASSWORD));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.LOGOUT_OTHER_SESSIONS));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.SESSIONS_LIST));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.GET_PROFILE));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.UPDATE_PROFILE));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.GET_PREFERENCES));
        assertEquals(Policy.AUTHENTICATED, CommandRouter.getPolicy(Commands.SET_PREFERENCES));

        assertEquals(Policy.MEMBER_OF_CONVERSATION, CommandRouter.getPolicy(Commands.SEARCH_MESSAGES));

        assertEquals(Policy.MEMBER_OF_CONVERSATION, CommandRouter.getPolicy(Commands.SEND_MESSAGE));
        assertEquals(Policy.MEMBER_OF_CONVERSATION, CommandRouter.getPolicy(Commands.EDIT_MESSAGE));
        assertEquals(Policy.MEMBER_OF_CONVERSATION, CommandRouter.getPolicy(Commands.DELETE_MESSAGE));
        assertEquals(Policy.MEMBER_OF_CONVERSATION, CommandRouter.getPolicy(Commands.MARK_DELIVERED));
        assertEquals(Policy.MEMBER_OF_CONVERSATION, CommandRouter.getPolicy(Commands.MARK_READ));
        assertEquals(Policy.MEMBER_OF_CONVERSATION, CommandRouter.getPolicy(Commands.TYPING));
        assertEquals(Policy.MEMBER_OF_CONVERSATION, CommandRouter.getPolicy(Commands.REACT));
        assertEquals(Policy.MEMBER_OF_CONVERSATION, CommandRouter.getPolicy(Commands.HISTORY));
        assertEquals(Policy.MEMBER_OF_CONVERSATION, CommandRouter.getPolicy(Commands.GROUP_LEAVE));
        assertEquals(Policy.MEMBER_OF_CONVERSATION, CommandRouter.getPolicy(Commands.GROUP_MEMBERS));
        assertEquals(Policy.MEMBER_OF_CONVERSATION, CommandRouter.getPolicy(Commands.GROUP_PINS));
        assertEquals(Policy.MEMBER_OF_CONVERSATION, CommandRouter.getPolicy(Commands.GROUP_MUTE));

        assertEquals(Policy.ADMIN_OF_GROUP, CommandRouter.getPolicy(Commands.GROUP_SET_ROLE));
        assertEquals(Policy.ADMIN_OF_GROUP, CommandRouter.getPolicy(Commands.GROUP_ADD_MEMBER));
        assertEquals(Policy.ADMIN_OF_GROUP, CommandRouter.getPolicy(Commands.GROUP_REMOVE_MEMBER));
        assertEquals(Policy.ADMIN_OF_GROUP, CommandRouter.getPolicy(Commands.GROUP_INVITE_GET));
        assertEquals(Policy.ADMIN_OF_GROUP, CommandRouter.getPolicy(Commands.GROUP_INVITE_REGENERATE));
        assertEquals(Policy.ADMIN_OF_GROUP, CommandRouter.getPolicy(Commands.GROUP_PIN));
        assertEquals(Policy.ADMIN_OF_GROUP, CommandRouter.getPolicy(Commands.GROUP_UPDATE_INFO));
    }
}
