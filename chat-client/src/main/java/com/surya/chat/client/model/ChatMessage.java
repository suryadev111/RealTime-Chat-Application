package com.surya.chat.client.model;

import java.time.Instant;

/**
 * Immutable chat message item rendered inside a {@link Conversation}.
 */
public record ChatMessage(
        String sender,
        String text,
        Instant timestamp,
        boolean incoming,
        boolean daySeparator,
        boolean showSender,
        boolean animate
) {
    public static ChatMessage of(String sender, String text, Instant timestamp, boolean incoming) {
        return new ChatMessage(sender, text, timestamp, incoming, false, false, true);
    }

    public static ChatMessage ofHistory(String sender, String text, Instant timestamp, boolean incoming) {
        return new ChatMessage(sender, text, timestamp, incoming, false, false, false);
    }

    public static ChatMessage groupOf(String sender, String text, Instant timestamp, boolean incoming) {
        return new ChatMessage(sender, text, timestamp, incoming, false, incoming, true);
    }

    public static ChatMessage groupHistoryOf(String sender, String text, Instant timestamp, boolean incoming) {
        return new ChatMessage(sender, text, timestamp, incoming, false, incoming, false);
    }

    public static ChatMessage separator(String label) {
        return new ChatMessage("", label, Instant.now(), false, true, false, false);
    }
}
