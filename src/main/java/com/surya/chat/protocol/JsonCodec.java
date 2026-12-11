package com.surya.chat.protocol;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.surya.chat.dao.ConversationSettingsDao;
import com.surya.chat.dao.MessageDao;
import com.surya.chat.model.Attachment;
import com.surya.chat.model.Group;
import com.surya.chat.model.Message;
import com.surya.chat.model.User;
import com.surya.chat.service.AccountService;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Builds Protocol v2 JSON reply and event lines.
 */
public final class JsonCodec {

    public static final ObjectMapper MAPPER = new ObjectMapper();

    private JsonCodec() {
    }

    public static String ok(String id) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        return serialize(node);
    }

    public static String okHello(String id) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        node.put("protocol", Commands.PROTOCOL_VERSION);
        return serialize(node);
    }

    public static String okAuth(String id, String username) {
        return okAuth(id, username, null, null);
    }

    public static String okAuth(String id, String username, String token, Instant expiresAt) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        node.put("username", username);
        if (token != null) {
            node.put("token", token);
        }
        if (expiresAt != null) {
            node.put("expiresAt", expiresAt.toString());
        }
        return serialize(node);
    }

    public static String okUsers(String id, String fieldName, List<String> items) {
        return okUsers(id, fieldName, items, null);
    }

    public static String okUsers(String id, String fieldName, List<String> items, Map<String, Instant> lastSeenMap) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        ArrayNode arr = node.putArray(fieldName);
        for (String item : items) {
            arr.add(item);
        }
        if (lastSeenMap != null) {
            ObjectNode ls = node.putObject("lastSeen");
            for (String item : items) {
                Instant ts = lastSeenMap.get(item);
                if (ts != null) {
                    ls.put(item, ts.toString());
                } else {
                    ls.putNull(item);
                }
            }
        }
        return serialize(node);
    }

    public static String okGroups(String id, List<Group.GroupSummary> summaries) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        ArrayNode names = node.putArray("groups");
        ArrayNode details = node.putArray("groupDetails");
        for (Group.GroupSummary g : summaries) {
            names.add(g.name());
            ObjectNode o = details.addObject();
            o.put("id", g.id());
            o.put("name", g.name());
            if (g.description() != null) {
                o.put("description", g.description());
            } else {
                o.putNull("description");
            }
            o.put("role", g.role());
            o.put("muted", g.muted());
        }
        return serialize(node);
    }

    public static String okGroupMembers(String id, String groupName, List<Group.MemberInfo> members) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        node.put("group", groupName);
        ArrayNode arr = node.putArray("members");
        for (Group.MemberInfo m : members) {
            ObjectNode o = arr.addObject();
            o.put("user", m.user());
            o.put("role", m.role());
            o.put("online", m.online());
        }
        return serialize(node);
    }

    public static String okGroupInvite(String id, String groupName, String code) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        node.put("group", groupName);
        node.put("code", code);
        return serialize(node);
    }

    public static String okGroupJoined(String id, Group group) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        node.put("groupId", group.getId());
        node.put("group", group.getName());
        if (group.getDescription() != null) {
            node.put("description", group.getDescription());
        } else {
            node.putNull("description");
        }
        return serialize(node);
    }

    public static String okGroupPins(String id, String groupName, List<Group.PinnedMessageInfo> pins) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        node.put("group", groupName);
        ArrayNode arr = node.putArray("pins");
        for (Group.PinnedMessageInfo p : pins) {
            ObjectNode o = arr.addObject();
            o.put("messageId", p.messageId());
            o.put("sender", p.sender());
            o.put("preview", p.preview() != null ? p.preview() : "");
            o.put("pinnedBy", p.pinnedBy());
            o.put("pinnedAt", p.pinnedAt().toString());
        }
        return serialize(node);
    }

    public static String eventGroupUpdate(
            String group,
            String kind,
            String user,
            String role,
            String oldName,
            String name,
            String description) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("event", Commands.EVENT_GROUP_UPDATE);
        node.put("group", group);
        node.put("kind", kind);
        if (user != null) {
            node.put("user", user);
        }
        if (role != null) {
            node.put("role", role);
        }
        if (oldName != null) {
            node.put("oldName", oldName);
        }
        if (name != null) {
            node.put("name", name);
        }
        if (description != null) {
            node.put("description", description);
        }
        return serialize(node);
    }

    public static String okSendMessage(String id, long messageId, Instant sentAt) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        node.put("messageId", messageId);
        node.put("sentAt", sentAt.toString());
        return serialize(node);
    }

    public static String okHistory(String id, List<Message> messages) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        ArrayNode arr = node.putArray("messages");
        for (Message msg : messages) {
            ObjectNode item = arr.addObject();
            item.put("messageId", msg.getId());
            item.put("from", msg.getSenderUsername());
            if (!msg.isDeleted()) {
                item.put("text", msg.getContent());
            }
            item.put("sentAt", msg.getSentAt().toString());
            item.put("edited", msg.isEdited());
            item.put("deleted", msg.isDeleted());
            putReplyTo(item, msg.getReplyTo());
            putAttachment(item, msg.isDeleted() ? null : msg.getAttachment());
            if (msg.getStatus() != null) {
                item.put("status", msg.getStatus());
            }
            if (msg.getDeliveredCount() != null) {
                item.put("deliveredCount", msg.getDeliveredCount());
                item.put("readCount", msg.getReadCount());
                item.put("memberCount", msg.getMemberCount());
            }
            putReactions(item, msg.getReactions());
        }
        return serialize(node);
    }

    public static String error(String id, String errorCode, String message) {
        ObjectNode node = MAPPER.createObjectNode();
        if (id != null && !id.isBlank()) {
            node.put("id", id);
        }
        node.put("ok", false);
        node.put("error", errorCode);
        node.put("message", message != null ? message : "Error");
        return serialize(node);
    }

    public static String rateLimited(String id, long retryAfterSeconds, String message) {
        ObjectNode node = MAPPER.createObjectNode();
        if (id != null && !id.isBlank()) {
            node.put("id", id);
        }
        node.put("ok", false);
        node.put("error", ErrorCodes.RATE_LIMITED);
        node.put("retryAfterSeconds", Math.max(1L, retryAfterSeconds));
        node.put("message", message != null ? message : "Rate limit exceeded");
        return serialize(node);
    }

    public static String eventMessage(Message msg, String conversation) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("event", Commands.EVENT_MESSAGE);
        node.put("messageId", msg.getId());
        node.put("conversation", conversation);
        node.put("from", msg.getSenderUsername());
        if (!msg.isDeleted()) {
            node.put("text", msg.getContent());
        }
        node.put("sentAt", msg.getSentAt().toString());
        node.put("edited", msg.isEdited());
        node.put("deleted", msg.isDeleted());
        putReplyTo(node, msg.getReplyTo());
        putAttachment(node, msg.isDeleted() ? null : msg.getAttachment());
        putReactions(node, msg.getReactions());
        return serialize(node);
    }

    public static String eventMessage(long messageId, String conversation, String from, String text, Instant sentAt) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("event", Commands.EVENT_MESSAGE);
        node.put("messageId", messageId);
        node.put("conversation", conversation);
        node.put("from", from);
        node.put("text", text);
        node.put("sentAt", sentAt.toString());
        node.put("edited", false);
        node.put("deleted", false);
        node.putNull("replyTo");
        return serialize(node);
    }

    public static String eventMessageEdited(long messageId, String conversation, String text, Instant editedAt) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("event", Commands.EVENT_MESSAGE_EDITED);
        node.put("messageId", messageId);
        node.put("conversation", conversation);
        node.put("text", text);
        node.put("editedAt", editedAt.toString());
        return serialize(node);
    }

    public static String eventMessageDeleted(long messageId, String conversation, Instant deletedAt) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("event", Commands.EVENT_MESSAGE_DELETED);
        node.put("messageId", messageId);
        node.put("conversation", conversation);
        node.put("deletedAt", deletedAt.toString());
        return serialize(node);
    }

    public static String eventDirectReceipt(String conversation, List<Long> messageIds, String status) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("event", Commands.EVENT_RECEIPT);
        node.put("conversation", conversation);
        ArrayNode arr = node.putArray("messageIds");
        for (Long id : messageIds) {
            arr.add(id);
        }
        node.put("status", status);
        return serialize(node);
    }

    public static String eventGroupReceipt(String conversation, long messageId, int deliveredCount, int readCount, int memberCount) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("event", Commands.EVENT_RECEIPT);
        node.put("conversation", conversation);
        node.put("messageId", messageId);
        node.put("deliveredCount", deliveredCount);
        node.put("readCount", readCount);
        node.put("memberCount", memberCount);
        return serialize(node);
    }

    public static String eventTyping(String conversation, String user, boolean typing) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("event", Commands.EVENT_TYPING);
        node.put("conversation", conversation);
        node.put("user", user);
        node.put("typing", typing);
        return serialize(node);
    }

    public static String eventReaction(String conversation, long messageId, String user, String emoji, boolean on) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("event", Commands.EVENT_REACTION);
        node.put("conversation", conversation);
        node.put("messageId", messageId);
        node.put("user", user);
        node.put("emoji", emoji);
        node.put("on", on);
        return serialize(node);
    }

    private static void putReactions(ObjectNode parent, List<Message.ReactionSummary> reactions) {
        ArrayNode arr = parent.putArray("reactions");
        if (reactions == null) {
            return;
        }
        for (Message.ReactionSummary r : reactions) {
            ObjectNode o = arr.addObject();
            o.put("emoji", r.emoji());
            o.put("count", r.count());
            o.put("mine", r.mine());
            ArrayNode usersArr = o.putArray("users");
            for (String u : r.users()) {
                usersArr.add(u);
            }
        }
    }

    private static void putAttachment(ObjectNode parent, Attachment.Summary attachment) {
        if (attachment == null) {
            parent.putNull("attachment");
            return;
        }
        ObjectNode att = parent.putObject("attachment");
        att.put("id", attachment.id());
        att.put("name", attachment.name());
        att.put("mime", attachment.mime());
        att.put("size", attachment.size());
        att.put("hasThumb", attachment.hasThumb());
    }

    private static void putReplyTo(ObjectNode parent, Message.ReplyInfo replyTo) {
        if (replyTo == null) {
            parent.putNull("replyTo");
            return;
        }
        ObjectNode r = parent.putObject("replyTo");
        r.put("messageId", replyTo.messageId());
        r.put("from", replyTo.from());
        if (replyTo.deleted() || replyTo.preview() == null) {
            r.putNull("preview");
        } else {
            r.put("preview", replyTo.preview());
        }
        r.put("deleted", replyTo.deleted());
    }

    public static String eventStatus(String user, boolean online) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("event", Commands.EVENT_STATUS);
        node.put("user", user);
        node.put("online", online);
        return serialize(node);
    }

    public static String eventIdleTimeout() {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("event", Commands.EVENT_IDLE_TIMEOUT);
        return serialize(node);
    }

    public static String okBlockedList(String id, List<String> blocked) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        ArrayNode arr = node.putArray("blocked");
        for (String u : blocked) {
            arr.add(u);
        }
        return serialize(node);
    }

    public static String okSearchUsers(String id, List<User.SearchResult> users) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        ArrayNode arr = node.putArray("users");
        for (User.SearchResult u : users) {
            ObjectNode o = arr.addObject();
            o.put("username", u.username());
            if (u.displayName() != null) {
                o.put("displayName", u.displayName());
            } else {
                o.putNull("displayName");
            }
            o.put("avatar", u.hasAvatar());
            o.put("online", u.online());
            if (u.lastSeenAt() != null) {
                o.put("lastSeenAt", u.lastSeenAt().toString());
            } else {
                o.putNull("lastSeenAt");
            }
        }
        return serialize(node);
    }

    public static String okSearchMessages(String id, List<MessageDao.SearchHit> hits) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        ArrayNode arr = node.putArray("results");
        for (MessageDao.SearchHit hit : hits) {
            ObjectNode o = arr.addObject();
            o.put("messageId", hit.messageId());
            o.put("conversation", hit.conversation());
            o.put("sender", hit.sender());
            o.put("snippet", hit.snippet());
            o.put("sentAt", hit.sentAt().toString());
        }
        return serialize(node);
    }

    public static String okConversationSettingsList(String id, List<ConversationSettingsDao.ConversationSetting> settings) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        ArrayNode arr = node.putArray("settings");
        for (ConversationSettingsDao.ConversationSetting s : settings) {
            ObjectNode o = arr.addObject();
            o.put("conversation", s.conversation());
            o.put("muted", s.muted());
            o.put("archived", s.archived());
        }
        return serialize(node);
    }

    public static String okConversationSettings(String id, ConversationSettingsDao.ConversationSetting s) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        node.put("conversation", s.conversation());
        node.put("muted", s.muted());
        node.put("archived", s.archived());
        return serialize(node);
    }

    public static String eventConversationSettings(ConversationSettingsDao.ConversationSetting s) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("event", Commands.EVENT_CONVERSATION_SETTINGS);
        node.put("conversation", s.conversation());
        node.put("muted", s.muted());
        node.put("archived", s.archived());
        return serialize(node);
    }

    public static String okSessionsList(String id, List<AccountService.SessionView> sessions) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        ArrayNode arr = node.putArray("sessions");
        for (AccountService.SessionView s : sessions) {
            ObjectNode o = arr.addObject();
            o.put("createdAt", s.createdAt().toString());
            o.put("lastSeenAt", s.lastSeenAt().toString());
            if (s.deviceLabel() != null) {
                o.put("deviceLabel", s.deviceLabel());
            } else {
                o.putNull("deviceLabel");
            }
            o.put("current", s.current());
        }
        return serialize(node);
    }

    public static String okProfile(String id, User.ProfileView profile) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        node.put("username", profile.username());
        if (profile.displayName() != null) {
            node.put("displayName", profile.displayName());
        } else {
            node.putNull("displayName");
        }
        if (profile.bio() != null) {
            node.put("bio", profile.bio());
        } else {
            node.putNull("bio");
        }
        boolean hasAvatar = profile.avatarAttachmentId() != null && !profile.avatarAttachmentId().isBlank();
        node.put("avatar", hasAvatar);
        if (hasAvatar) {
            node.put("avatarAttachmentId", profile.avatarAttachmentId());
        } else {
            node.putNull("avatarAttachmentId");
        }
        node.put("online", profile.online());
        if (profile.lastSeenAt() != null) {
            node.put("lastSeenAt", profile.lastSeenAt().toString());
        } else {
            node.putNull("lastSeenAt");
        }
        return serialize(node);
    }

    public static String okPreferences(String id, User user, boolean sendReadReceipts) {
        ObjectNode node = MAPPER.createObjectNode();
        putId(node, id);
        node.put("ok", true);
        node.put("soundEnabled", user.isSoundEnabled());
        node.put("desktopNotifications", user.isDesktopNotifications());
        node.put("notifyMentionsOrDms", user.isNotifyOnlyMentionsOrDMs());
        node.put("sendReadReceipts", sendReadReceipts);
        node.put("unarchiveOnMessage", user.isUnarchiveOnMessage());
        return serialize(node);
    }

    public static String eventSessionRevoked(String reason) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("event", Commands.EVENT_SESSION_REVOKED);
        node.put("reason", reason);
        return serialize(node);
    }

    private static void putId(ObjectNode node, String id) {
        if (id != null) {
            node.put("id", id);
        }
    }

    private static String serialize(ObjectNode node) {
        try {
            return MAPPER.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize JSON", e);
        }
    }
}
