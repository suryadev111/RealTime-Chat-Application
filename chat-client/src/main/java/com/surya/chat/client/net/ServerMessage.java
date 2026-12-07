package com.surya.chat.client.net;

import java.time.Instant;
import java.util.List;

/**
 * Typed representation of a line sent from the chat server to the client.
 */
public sealed interface ServerMessage permits
        ServerMessage.Ok,
        ServerMessage.Error,
        ServerMessage.DirectMessage,
        ServerMessage.GroupMessage,
        ServerMessage.Status,
        ServerMessage.Users,
        ServerMessage.AllUsers,
        ServerMessage.Groups,
        ServerMessage.History {

    record Ok(String message) implements ServerMessage {
    }

    record Error(String reason) implements ServerMessage {
    }

    record DirectMessage(String fromUser, String text, Instant timestamp) implements ServerMessage {
    }

    record GroupMessage(String group, String fromUser, String text, Instant timestamp) implements ServerMessage {
    }

    record Status(String username, boolean online) implements ServerMessage {
    }

    record Users(List<String> usernames) implements ServerMessage {
    }

    record AllUsers(List<String> usernames) implements ServerMessage {
    }

    record Groups(List<String> groups) implements ServerMessage {
    }

    record History(String sender, String text, Instant timestamp) implements ServerMessage {
    }
}
