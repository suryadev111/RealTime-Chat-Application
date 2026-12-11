package com.surya.chat.client.net;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.surya.chat.client.net.ServerMessage.GroupMemberItem;
import com.surya.chat.client.net.ServerMessage.GroupPinItem;
import com.surya.chat.client.net.ServerMessage.GroupSummaryItem;
import com.surya.chat.client.net.ServerMessage.HistoryItem;
import com.surya.chat.client.net.ServerMessage.ReactionItem;
import com.surya.chat.client.net.ServerMessage.ReplyPreview;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * Parses Protocol v2 JSON lines from the server and builds JSON request lines.
 */
public final class ServerMessageParser {

    public static final int PROTOCOL_VERSION = 2;
    public static final ObjectMapper MAPPER = new ObjectMapper();

    private ServerMessageParser() {
    }

    public static ServerMessage parse(String line) {
        if (line == null || line.isBlank()) {
            throw new IllegalArgumentException("Empty server line");
        }

        JsonNode root;
        try {
            root = MAPPER.readTree(line);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid JSON from server", e);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Server line must be a JSON object");
        }

        if (root.has("event")) {
            return parseEvent(root);
        }
        if (root.has("ok") && root.get("ok").isBoolean()) {
            return parseReply(root);
        }
        throw new IllegalArgumentException("Unknown server JSON payload: " + line);
    }

    private static ServerMessage parseEvent(JsonNode root) {
        String event = requireText(root, "event");
        return switch (event) {
            case "MESSAGE" -> {
                long messageId = requireLong(root, "messageId");
                String conversation = requireText(root, "conversation");
                String from = requireText(root, "from");
                boolean edited = root.path("edited").asBoolean(false);
                boolean deleted = root.path("deleted").asBoolean(false);
                String text = deleted ? null : requireNonNullText(root, "text");
                Instant sentAt = parseInstant(requireText(root, "sentAt"));
                ReplyPreview replyTo = parseReplyPreview(root.get("replyTo"));
                List<ReactionItem> reactions = parseReactions(root.get("reactions"));
                ServerMessage.AttachmentItem attachment = parseAttachment(root.get("attachment"));
                yield new ServerMessage.MessageEvent(messageId, conversation, from, text, sentAt, edited, deleted, replyTo, reactions, attachment);
            }
            case "MESSAGE_EDITED" -> {
                long messageId = requireLong(root, "messageId");
                String conversation = requireText(root, "conversation");
                String text = requireNonNullText(root, "text");
                Instant editedAt = parseInstant(requireText(root, "editedAt"));
                yield new ServerMessage.MessageEditedEvent(messageId, conversation, text, editedAt);
            }
            case "MESSAGE_DELETED" -> {
                long messageId = requireLong(root, "messageId");
                String conversation = requireText(root, "conversation");
                Instant deletedAt = parseInstant(requireText(root, "deletedAt"));
                yield new ServerMessage.MessageDeletedEvent(messageId, conversation, deletedAt);
            }
            case "RECEIPT" -> {
                String conversation = requireText(root, "conversation");
                List<Long> messageIds = parseLongList(root.get("messageIds"));
                String status = optionalText(root, "status");
                Long messageId = root.has("messageId") && root.get("messageId").isNumber() ? root.get("messageId").asLong() : null;
                Integer deliveredCount = root.has("deliveredCount") && root.get("deliveredCount").isInt() ? root.get("deliveredCount").asInt() : null;
                Integer readCount = root.has("readCount") && root.get("readCount").isInt() ? root.get("readCount").asInt() : null;
                Integer memberCount = root.has("memberCount") && root.get("memberCount").isInt() ? root.get("memberCount").asInt() : null;
                yield new ServerMessage.ReceiptEvent(conversation, messageIds, status, messageId, deliveredCount, readCount, memberCount);
            }
            case "TYPING" -> {
                String conversation = requireText(root, "conversation");
                String user = requireText(root, "user");
                boolean typing = root.path("typing").asBoolean(false);
                yield new ServerMessage.TypingEvent(conversation, user, typing);
            }
            case "REACTION" -> {
                String conversation = requireText(root, "conversation");
                long messageId = requireLong(root, "messageId");
                String user = requireText(root, "user");
                String emoji = requireText(root, "emoji");
                boolean on = root.path("on").asBoolean(false);
                yield new ServerMessage.ReactionEvent(conversation, messageId, user, emoji, on);
            }
            case "GROUP_UPDATE" -> {
                String group = requireText(root, "group");
                String kind = requireText(root, "kind");
                String user = optionalText(root, "user");
                String role = optionalText(root, "role");
                String oldName = optionalText(root, "oldName");
                String name = optionalText(root, "name");
                String description = optionalText(root, "description");
                yield new ServerMessage.GroupUpdateEvent(group, kind, user, role, oldName, name, description);
            }
            case "STATUS" -> {
                String user = requireText(root, "user");
                JsonNode onlineNode = root.get("online");
                if (onlineNode == null || !onlineNode.isBoolean()) {
                    throw new IllegalArgumentException("Missing online boolean in STATUS event");
                }
                yield new ServerMessage.StatusEvent(user, onlineNode.asBoolean());
            }
            case "CONVERSATION_SETTINGS" -> new ServerMessage.ConversationSettingsEvent(
                    requireText(root, "conversation"),
                    root.path("muted").asBoolean(false),
                    root.path("archived").asBoolean(false));
            case "SESSION_REVOKED" -> new ServerMessage.SessionRevokedEvent(
                    optionalText(root, "reason"));
            case "IDLE_TIMEOUT" -> new ServerMessage.IdleTimeoutEvent();
            default -> throw new IllegalArgumentException("Unknown server event: " + event);
        };
    }

    private static ServerMessage.Reply parseReply(JsonNode root) {
        String id = optionalText(root, "id");
        boolean ok = root.get("ok").asBoolean();
        String error = optionalText(root, "error");
        String message = optionalText(root, "message");
        Integer protocol = root.has("protocol") && root.get("protocol").isInt() ? root.get("protocol").asInt() : null;
        String username = optionalText(root, "username");
        String token = optionalText(root, "token");
        Instant expiresAt = root.has("expiresAt") && root.get("expiresAt").isTextual() ? parseInstant(root.get("expiresAt").asText()) : null;
        Long messageId = root.has("messageId") && root.get("messageId").isNumber() ? root.get("messageId").asLong() : null;
        Instant sentAt = root.has("sentAt") && root.get("sentAt").isTextual() ? parseInstant(root.get("sentAt").asText()) : null;

        List<String> users = (root.has("users") && root.get("users").isArray()
                && !root.get("users").isEmpty() && root.get("users").get(0).isTextual())
                ? parseStringList(root.get("users"))
                : (root.has("users") && root.get("users").isArray() && root.get("users").isEmpty() ? List.of() : null);
        List<String> groups = parseStringList(root.get("groups"));
        List<HistoryItem> messages = parseHistoryItems(root.get("messages"));
        List<GroupSummaryItem> groupDetails = parseGroupDetails(root.get("groupDetails"));
        String group = optionalText(root, "group");
        Integer groupId = root.has("groupId") && root.get("groupId").isInt() ? root.get("groupId").asInt() : null;
        String code = optionalText(root, "code");
        String description = optionalText(root, "description");
        List<GroupMemberItem> members = parseGroupMembers(root.get("members"));
        List<GroupPinItem> pins = parseGroupPins(root.get("pins"));

        return new ServerMessage.Reply(id, ok, error, message, protocol, username, token, expiresAt,
                messageId, sentAt, users, groups, messages, groupDetails, group, groupId, code, description, members, pins, root);
    }

    private static List<GroupSummaryItem> parseGroupDetails(JsonNode arr) {
        if (arr == null || !arr.isArray()) {
            return null;
        }
        List<GroupSummaryItem> list = new ArrayList<>(arr.size());
        for (JsonNode n : arr) {
            if (!n.isObject()) {
                continue;
            }
            list.add(new GroupSummaryItem(
                    n.path("id").asInt(0),
                    requireText(n, "name"),
                    optionalText(n, "description"),
                    n.path("role").asText("MEMBER"),
                    n.path("muted").asBoolean(false)
            ));
        }
        return List.copyOf(list);
    }

    private static List<GroupMemberItem> parseGroupMembers(JsonNode arr) {
        if (arr == null || !arr.isArray()) {
            return null;
        }
        List<GroupMemberItem> list = new ArrayList<>(arr.size());
        for (JsonNode n : arr) {
            if (!n.isObject()) {
                continue;
            }
            list.add(new GroupMemberItem(
                    requireText(n, "user"),
                    n.path("role").asText("MEMBER"),
                    n.path("online").asBoolean(false)
            ));
        }
        return List.copyOf(list);
    }

    private static List<GroupPinItem> parseGroupPins(JsonNode arr) {
        if (arr == null || !arr.isArray()) {
            return null;
        }
        List<GroupPinItem> list = new ArrayList<>(arr.size());
        for (JsonNode n : arr) {
            if (!n.isObject()) {
                continue;
            }
            list.add(new GroupPinItem(
                    requireLong(n, "messageId"),
                    requireText(n, "sender"),
                    n.path("preview").asText(""),
                    requireText(n, "pinnedBy"),
                    parseInstant(requireText(n, "pinnedAt"))
            ));
        }
        return List.copyOf(list);
    }

    private static List<String> parseStringList(JsonNode arrayNode) {
        if (arrayNode == null || !arrayNode.isArray()) {
            return null;
        }
        List<String> list = new ArrayList<>(arrayNode.size());
        for (JsonNode item : arrayNode) {
            if (item.isTextual()) {
                list.add(item.asText());
            }
        }
        return List.copyOf(list);
    }

    private static List<HistoryItem> parseHistoryItems(JsonNode arrayNode) {
        if (arrayNode == null || !arrayNode.isArray()) {
            return null;
        }
        List<HistoryItem> items = new ArrayList<>(arrayNode.size());
        for (JsonNode item : arrayNode) {
            long msgId = requireLong(item, "messageId");
            String from = requireText(item, "from");
            boolean edited = item.path("edited").asBoolean(false);
            boolean deleted = item.path("deleted").asBoolean(false);
            String text = deleted ? null : requireNonNullText(item, "text");
            Instant sentAt = parseInstant(requireText(item, "sentAt"));
            ReplyPreview replyTo = parseReplyPreview(item.get("replyTo"));
            String status = optionalText(item, "status");
            Integer deliveredCount = item.has("deliveredCount") && item.get("deliveredCount").isInt() ? item.get("deliveredCount").asInt() : null;
            Integer readCount = item.has("readCount") && item.get("readCount").isInt() ? item.get("readCount").asInt() : null;
            Integer memberCount = item.has("memberCount") && item.get("memberCount").isInt() ? item.get("memberCount").asInt() : null;
            List<ReactionItem> reactions = parseReactions(item.get("reactions"));
            ServerMessage.AttachmentItem attachment = parseAttachment(item.get("attachment"));
            items.add(new HistoryItem(msgId, from, text, sentAt, edited, deleted, replyTo,
                    status, deliveredCount, readCount, memberCount, reactions, attachment));
        }
        return List.copyOf(items);
    }

    private static ServerMessage.AttachmentItem parseAttachment(JsonNode attNode) {
        if (attNode == null || attNode.isNull() || !attNode.isObject()) {
            return null;
        }
        String id = optionalText(attNode, "id");
        String name = optionalText(attNode, "name");
        String mime = optionalText(attNode, "mime");
        long size = attNode.path("size").asLong(0L);
        boolean hasThumb = attNode.path("hasThumb").asBoolean(false);
        if (id == null || mime == null) {
            return null;
        }
        return new ServerMessage.AttachmentItem(id, name != null ? name : "attachment", mime, size, hasThumb);
    }

    private static List<Long> parseLongList(JsonNode arrayNode) {
        if (arrayNode == null || !arrayNode.isArray()) {
            return null;
        }
        List<Long> list = new ArrayList<>(arrayNode.size());
        for (JsonNode n : arrayNode) {
            if (n.isNumber()) {
                list.add(n.asLong());
            }
        }
        return List.copyOf(list);
    }

    private static List<ReactionItem> parseReactions(JsonNode arrayNode) {
        if (arrayNode == null || !arrayNode.isArray()) {
            return List.of();
        }
        List<ReactionItem> list = new ArrayList<>(arrayNode.size());
        for (JsonNode n : arrayNode) {
            if (!n.isObject()) {
                continue;
            }
            String emoji = optionalText(n, "emoji");
            int count = n.path("count").asInt(0);
            boolean mine = n.path("mine").asBoolean(false);
            List<String> users = parseStringList(n.get("users"));
            if (emoji != null && count > 0) {
                list.add(new ReactionItem(emoji, count, mine, users != null ? users : List.of()));
            }
        }
        return List.copyOf(list);
    }

    private static ReplyPreview parseReplyPreview(JsonNode node) {
        if (node == null || node.isNull() || !node.isObject()) {
            return null;
        }
        long messageId = requireLong(node, "messageId");
        String from = requireText(node, "from");
        boolean deleted = node.path("deleted").asBoolean(false);
        String preview = optionalText(node, "preview");
        return new ReplyPreview(messageId, from, preview, deleted);
    }

    // Request builders

    public static String buildHello(String id, String clientName) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "HELLO");
        node.put("protocol", PROTOCOL_VERSION);
        node.put("client", clientName);
        return serialize(node);
    }

    public static String buildAuth(String id, String type, String username, String password) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", type);
        node.put("username", username);
        node.put("password", password);
        return serialize(node);
    }

    public static String buildSimple(String id, String type) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", type);
        return serialize(node);
    }

    public static String buildPing(String id) {
        return buildSimple(id, "PING");
    }

    public static String buildResume(String id, String token) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "RESUME");
        node.put("token", token);
        return serialize(node);
    }

    public static String buildSendMessage(String id, String conversation, String text, String clientMsgId) {
        return buildSendMessage(id, conversation, text, clientMsgId, null);
    }

    public static String buildSendMessage(String id, String conversation, String text, String clientMsgId, Long replyTo) {
        return buildSendMessage(id, conversation, text, clientMsgId, replyTo, null);
    }

    public static String buildSendMessage(
            String id, String conversation, String text, String clientMsgId, Long replyTo, String attachmentId) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "SEND_MESSAGE");
        node.put("conversation", conversation);
        node.put("text", text != null ? text : "");
        if (clientMsgId != null && !clientMsgId.isBlank()) {
            node.put("clientMsgId", clientMsgId);
        }
        if (replyTo != null && replyTo > 0) {
            node.put("replyTo", replyTo);
        }
        if (attachmentId != null && !attachmentId.isBlank()) {
            node.put("attachmentId", attachmentId);
        }
        return serialize(node);
    }

    public static String buildEditMessage(String id, long messageId, String text) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "EDIT_MESSAGE");
        node.put("messageId", messageId);
        node.put("text", text);
        return serialize(node);
    }

    public static String buildDeleteMessage(String id, long messageId) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "DELETE_MESSAGE");
        node.put("messageId", messageId);
        return serialize(node);
    }

    public static String buildMarkDelivered(String id, List<Long> messageIds) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "MARK_DELIVERED");
        ArrayNode arr = node.putArray("messageIds");
        for (Long msgId : messageIds) {
            arr.add(msgId);
        }
        return serialize(node);
    }

    public static String buildMarkRead(String id, String conversation, long upToMessageId) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "MARK_READ");
        node.put("conversation", conversation);
        node.put("upToMessageId", upToMessageId);
        return serialize(node);
    }

    public static String buildSetPrivacy(String id, boolean sendReadReceipts) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "SET_PRIVACY");
        node.put("sendReadReceipts", sendReadReceipts);
        return serialize(node);
    }

    public static String buildTyping(String id, String conversation, boolean typing) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "TYPING");
        node.put("conversation", conversation);
        node.put("typing", typing);
        return serialize(node);
    }

    public static String buildReact(String id, long messageId, String emoji, boolean on) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "REACT");
        node.put("messageId", messageId);
        node.put("emoji", emoji);
        node.put("on", on);
        return serialize(node);
    }

    public static String buildHistory(String id, String conversation, int limit) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "HISTORY");
        node.put("conversation", conversation);
        node.put("limit", limit);
        return serialize(node);
    }

    public static String buildGroupAction(String id, String type, String groupName) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", type);
        node.put("name", groupName);
        return serialize(node);
    }

    public static String buildGroupByField(String id, String type, String groupName) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", type);
        node.put("group", groupName);
        return serialize(node);
    }

    public static String buildGroupMemberAction(String id, String type, String groupName, String user) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", type);
        node.put("group", groupName);
        node.put("user", user);
        return serialize(node);
    }

    public static String buildGroupSetRole(String id, String groupName, String user, String role) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "GROUP_SET_ROLE");
        node.put("group", groupName);
        node.put("user", user);
        node.put("role", role);
        return serialize(node);
    }

    public static String buildGroupJoinByCode(String id, String code) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "GROUP_JOIN_BY_CODE");
        node.put("code", code);
        return serialize(node);
    }

    public static String buildGroupPin(String id, String groupName, long messageId, boolean on) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "GROUP_PIN");
        node.put("group", groupName);
        node.put("messageId", messageId);
        node.put("on", on);
        return serialize(node);
    }

    public static String buildGroupMute(String id, String groupName, boolean muted) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "GROUP_MUTE");
        node.put("group", groupName);
        node.put("muted", muted);
        return serialize(node);
    }

    public static String buildGroupUpdateInfo(String id, String groupName, String newName, String description) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "GROUP_UPDATE_INFO");
        node.put("group", groupName);
        if (newName != null) {
            node.put("name", newName);
        }
        if (description != null) {
            node.put("description", description);
        }
        return serialize(node);
    }

    public static String buildBlockUser(String id, String user) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "BLOCK_USER");
        node.put("user", user);
        return serialize(node);
    }

    public static String buildUnblockUser(String id, String user) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "UNBLOCK_USER");
        node.put("user", user);
        return serialize(node);
    }

    public static String buildSearchUsers(String id, String query, int limit) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "SEARCH_USERS");
        node.put("query", query);
        node.put("limit", limit);
        return serialize(node);
    }

    public static String buildSearchMessages(String id, String conversation, String query,
                                             String from, String to, int limit, Long before) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "SEARCH_MESSAGES");
        if (conversation != null && !conversation.isBlank()) {
            node.put("conversation", conversation);
        }
        node.put("query", query);
        if (from != null && !from.isBlank()) {
            node.put("from", from);
        }
        if (to != null && !to.isBlank()) {
            node.put("to", to);
        }
        node.put("limit", limit);
        if (before != null) {
            node.put("before", before);
        }
        return serialize(node);
    }

    public static String buildSetConversationSettings(String id, String conversation, Boolean muted, Boolean archived) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "SET_CONVERSATION_SETTINGS");
        node.put("conversation", conversation);
        if (muted != null) {
            node.put("muted", muted);
        }
        if (archived != null) {
            node.put("archived", archived);
        }
        return serialize(node);
    }

    public static String buildChangePassword(String id, String oldPassword, String newPassword) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "CHANGE_PASSWORD");
        node.put("oldPassword", oldPassword);
        node.put("newPassword", newPassword);
        return serialize(node);
    }

    public static String buildGetProfile(String id, String user) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "GET_PROFILE");
        node.put("user", user);
        return serialize(node);
    }

    public static String buildUpdateProfile(String id, String displayName, String bio, String avatarAttachmentId) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "UPDATE_PROFILE");
        if (displayName != null) {
            node.put("displayName", displayName);
        }
        if (bio != null) {
            node.put("bio", bio);
        }
        if (avatarAttachmentId != null) {
            node.put("avatarAttachmentId", avatarAttachmentId);
        }
        return serialize(node);
    }

    public static String buildSetPreferences(String id, Boolean soundEnabled, Boolean desktopNotifications,
                                             Boolean notifyMentionsOrDms, Boolean sendReadReceipts, Boolean unarchiveOnMessage) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", "SET_PREFERENCES");
        if (soundEnabled != null) node.put("soundEnabled", soundEnabled);
        if (desktopNotifications != null) node.put("desktopNotifications", desktopNotifications);
        if (notifyMentionsOrDms != null) node.put("notifyMentionsOrDms", notifyMentionsOrDms);
        if (sendReadReceipts != null) node.put("sendReadReceipts", sendReadReceipts);
        if (unarchiveOnMessage != null) node.put("unarchiveOnMessage", unarchiveOnMessage);
        return serialize(node);
    }

    public static List<String> extractBlockedList(ServerMessage.Reply reply) {
        if (reply == null || reply.raw() == null || !reply.raw().has("blocked")) {
            return List.of();
        }
        return parseStringList(reply.raw().get("blocked"));
    }

    public static List<ServerMessage.UserSearchItem> extractUserSearchResults(ServerMessage.Reply reply) {
        List<ServerMessage.UserSearchItem> list = new ArrayList<>();
        if (reply == null || reply.raw() == null || !reply.raw().has("users")) {
            return list;
        }
        for (JsonNode n : reply.raw().get("users")) {
            if (!n.isObject()) continue;
            Instant ls = n.has("lastSeenAt") && n.get("lastSeenAt").isTextual()
                    ? parseInstant(n.get("lastSeenAt").asText()) : null;
            list.add(new ServerMessage.UserSearchItem(
                    requireText(n, "username"),
                    optionalText(n, "displayName"),
                    n.path("avatar").asBoolean(false),
                    n.path("online").asBoolean(false),
                    ls));
        }
        return list;
    }

    public static List<ServerMessage.MessageSearchItem> extractMessageSearchResults(ServerMessage.Reply reply) {
        List<ServerMessage.MessageSearchItem> list = new ArrayList<>();
        if (reply == null || reply.raw() == null || !reply.raw().has("results")) {
            return list;
        }
        for (JsonNode n : reply.raw().get("results")) {
            if (!n.isObject()) continue;
            list.add(new ServerMessage.MessageSearchItem(
                    n.path("messageId").asLong(),
                    requireText(n, "conversation"),
                    requireText(n, "sender"),
                    optionalText(n, "snippet"),
                    parseInstant(requireText(n, "sentAt"))));
        }
        return list;
    }

    public static List<ServerMessage.ConversationSettingItem> extractConversationSettings(ServerMessage.Reply reply) {
        List<ServerMessage.ConversationSettingItem> list = new ArrayList<>();
        if (reply == null || reply.raw() == null || !reply.raw().has("settings")) {
            return list;
        }
        for (JsonNode n : reply.raw().get("settings")) {
            if (!n.isObject()) continue;
            list.add(new ServerMessage.ConversationSettingItem(
                    requireText(n, "conversation"),
                    n.path("muted").asBoolean(false),
                    n.path("archived").asBoolean(false)));
        }
        return list;
    }

    public static List<ServerMessage.SessionInfoItem> extractSessions(ServerMessage.Reply reply) {
        List<ServerMessage.SessionInfoItem> list = new ArrayList<>();
        if (reply == null || reply.raw() == null || !reply.raw().has("sessions")) {
            return list;
        }
        for (JsonNode n : reply.raw().get("sessions")) {
            if (!n.isObject()) continue;
            list.add(new ServerMessage.SessionInfoItem(
                    parseInstant(requireText(n, "createdAt")),
                    parseInstant(requireText(n, "lastSeenAt")),
                    optionalText(n, "deviceLabel"),
                    n.path("current").asBoolean(false)));
        }
        return list;
    }

    public static java.util.Map<String, Instant> extractLastSeenMap(ServerMessage.Reply reply) {
        java.util.Map<String, Instant> map = new java.util.HashMap<>();
        if (reply == null || reply.raw() == null || !reply.raw().has("lastSeen") || !reply.raw().get("lastSeen").isObject()) {
            return map;
        }
        for (var entry : reply.raw().get("lastSeen").properties()) {
            if (entry.getValue().isTextual()) {
                try {
                    map.put(entry.getKey(), parseInstant(entry.getValue().asText()));
                } catch (Exception ignored) {
                }
            }
        }
        return map;
    }

    private static String serialize(ObjectNode node) {
        try {
            return MAPPER.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize JSON request", e);
        }
    }

    private static String optionalText(JsonNode root, String field) {
        JsonNode node = root.get(field);
        return (node != null && node.isTextual()) ? node.asText() : null;
    }

    private static String requireText(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || !node.isTextual() || node.asText().isBlank()) {
            throw new IllegalArgumentException("Missing or blank field: " + field);
        }
        return node.asText();
    }

    private static String requireNonNullText(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || !node.isTextual()) {
            throw new IllegalArgumentException("Missing text field: " + field);
        }
        return node.asText();
    }

    private static long requireLong(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || !node.isNumber()) {
            throw new IllegalArgumentException("Missing numeric field: " + field);
        }
        return node.asLong();
    }

    private static Instant parseInstant(String raw) {
        try {
            return Instant.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid ISO-8601 timestamp: " + raw, e);
        }
    }
}
