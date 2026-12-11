package com.surya.chat.client.net;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;

/**
 * Typed representation of a Protocol v2 JSON line sent from the server to the client.
 */
public sealed interface ServerMessage permits
        ServerMessage.Reply,
        ServerMessage.MessageEvent,
        ServerMessage.MessageEditedEvent,
        ServerMessage.MessageDeletedEvent,
        ServerMessage.ReceiptEvent,
        ServerMessage.TypingEvent,
        ServerMessage.ReactionEvent,
        ServerMessage.GroupUpdateEvent,
        ServerMessage.ConversationSettingsEvent,
        ServerMessage.SessionRevokedEvent,
        ServerMessage.StatusEvent,
        ServerMessage.IdleTimeoutEvent {

    record ReplyPreview(long messageId, String from, String preview, boolean deleted) {
    }

    record AttachmentItem(String id, String name, String mime, long size, boolean hasThumb) {
    }

    record ReactionItem(String emoji, int count, boolean mine, List<String> users) {
    }

    record GroupSummaryItem(int id, String name, String description, String role, boolean muted) {
    }

    record GroupMemberItem(String user, String role, boolean online) {
    }

    record GroupPinItem(long messageId, String sender, String preview, String pinnedBy, Instant pinnedAt) {
    }

    record UserSearchItem(String username, String displayName, boolean hasAvatar, boolean online, Instant lastSeenAt) {
    }

    record MessageSearchItem(long messageId, String conversation, String sender, String snippet, Instant sentAt) {
    }

    record ConversationSettingItem(String conversation, boolean muted, boolean archived) {
    }

    record SessionInfoItem(Instant createdAt, Instant lastSeenAt, String deviceLabel, boolean current) {
    }

    record HistoryItem(
            long messageId,
            String from,
            String text,
            Instant sentAt,
            boolean edited,
            boolean deleted,
            ReplyPreview replyTo,
            String status,
            Integer deliveredCount,
            Integer readCount,
            Integer memberCount,
            List<ReactionItem> reactions,
            AttachmentItem attachment
    ) {
        public HistoryItem(long messageId, String from, String text, Instant sentAt) {
            this(messageId, from, text, sentAt, false, false, null, null, null, null, null, List.of(), null);
        }

        public HistoryItem(long messageId, String from, String text, Instant sentAt,
                           boolean edited, boolean deleted, ReplyPreview replyTo) {
            this(messageId, from, text, sentAt, edited, deleted, replyTo, null, null, null, null, List.of(), null);
        }

        public HistoryItem(long messageId, String from, String text, Instant sentAt,
                           boolean edited, boolean deleted, ReplyPreview replyTo,
                           String status, Integer deliveredCount, Integer readCount, Integer memberCount,
                           List<ReactionItem> reactions) {
            this(messageId, from, text, sentAt, edited, deleted, replyTo,
                    status, deliveredCount, readCount, memberCount, reactions, null);
        }
    }

    record Reply(
            String id,
            boolean ok,
            String error,
            String message,
            Integer protocol,
            String username,
            String token,
            Instant expiresAt,
            Long messageId,
            Instant sentAt,
            List<String> users,
            List<String> groups,
            List<HistoryItem> messages,
            List<GroupSummaryItem> groupDetails,
            String group,
            Integer groupId,
            String code,
            String description,
            List<GroupMemberItem> members,
            List<GroupPinItem> pins,
            JsonNode raw
    ) implements ServerMessage {
        public Reply(
                String id, boolean ok, String error, String message, Integer protocol, String username,
                String token, Instant expiresAt, Long messageId, Instant sentAt,
                List<String> users, List<String> groups, List<HistoryItem> messages,
                List<GroupSummaryItem> groupDetails, String group, Integer groupId,
                String code, String description, List<GroupMemberItem> members, List<GroupPinItem> pins) {
            this(id, ok, error, message, protocol, username, token, expiresAt, messageId, sentAt,
                    users, groups, messages, groupDetails, group, groupId, code, description, members, pins, null);
        }

        public Reply(
                String id, boolean ok, String error, String message, Integer protocol, String username,
                String token, Instant expiresAt, Long messageId, Instant sentAt,
                List<String> users, List<String> groups, List<HistoryItem> messages) {
            this(id, ok, error, message, protocol, username, token, expiresAt, messageId, sentAt,
                    users, groups, messages, null, null, null, null, null, null, null, null);
        }
    }

    record MessageEvent(
            long messageId,
            String conversation,
            String from,
            String text,
            Instant sentAt,
            boolean edited,
            boolean deleted,
            ReplyPreview replyTo,
            List<ReactionItem> reactions,
            AttachmentItem attachment
    ) implements ServerMessage {
        public MessageEvent(long messageId, String conversation, String from, String text, Instant sentAt) {
            this(messageId, conversation, from, text, sentAt, false, false, null, List.of(), null);
        }

        public MessageEvent(long messageId, String conversation, String from, String text, Instant sentAt,
                            boolean edited, boolean deleted, ReplyPreview replyTo, List<ReactionItem> reactions) {
            this(messageId, conversation, from, text, sentAt, edited, deleted, replyTo, reactions, null);
        }

        public MessageEvent(long messageId, String conversation, String from, String text, Instant sentAt,
                            boolean edited, boolean deleted, ReplyPreview replyTo) {
            this(messageId, conversation, from, text, sentAt, edited, deleted, replyTo, List.of());
        }
    }

    record MessageEditedEvent(
            long messageId,
            String conversation,
            String text,
            Instant editedAt
    ) implements ServerMessage {
    }

    record MessageDeletedEvent(
            long messageId,
            String conversation,
            Instant deletedAt
    ) implements ServerMessage {
    }

    record ReceiptEvent(
            String conversation,
            List<Long> messageIds,
            String status,
            Long messageId,
            Integer deliveredCount,
            Integer readCount,
            Integer memberCount
    ) implements ServerMessage {
    }

    record TypingEvent(
            String conversation,
            String user,
            boolean typing
    ) implements ServerMessage {
    }

    record ReactionEvent(
            String conversation,
            long messageId,
            String user,
            String emoji,
            boolean on
    ) implements ServerMessage {
    }

    record GroupUpdateEvent(
            String group,
            String kind,
            String user,
            String role,
            String oldName,
            String name,
            String description
    ) implements ServerMessage {
    }

    record StatusEvent(String user, boolean online) implements ServerMessage {
    }

    record ConversationSettingsEvent(String conversation, boolean muted, boolean archived) implements ServerMessage {
    }

    record SessionRevokedEvent(String reason) implements ServerMessage {
    }

    record IdleTimeoutEvent() implements ServerMessage {
    }
}
