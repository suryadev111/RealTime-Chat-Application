package com.surya.chat.service;

import com.surya.chat.dao.AttachmentDao;
import com.surya.chat.dao.BlockDao;
import com.surya.chat.dao.ConversationSettingsDao;
import com.surya.chat.dao.GroupDao;
import com.surya.chat.dao.MessageDao;
import com.surya.chat.dao.MessageStatusDao;
import com.surya.chat.dao.ReactionDao;
import com.surya.chat.dao.UserDao;
import com.surya.chat.model.Group;
import com.surya.chat.model.Message;
import com.surya.chat.model.User;
import com.surya.chat.network.ClientHandler;
import com.surya.chat.network.SessionRegistry;
import com.surya.chat.protocol.Commands;
import com.surya.chat.protocol.ErrorCodes;
import com.surya.chat.protocol.JsonCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Handles one-on-one message persistence, real-time delivery, offline delivery, and history retrieval.
 */
public class MessageService {

    private static final Logger log = LoggerFactory.getLogger(MessageService.class);

    private final UserDao userDao;
    private final GroupDao groupDao;
    private final MessageDao messageDao;
    private final MessageStatusDao messageStatusDao;
    private final ReactionDao reactionDao;
    private final SessionRegistry sessionRegistry;
    private AttachmentDao attachmentDao;
    private AttachmentService attachmentService;
    private BlockDao blockDao;
    private ConversationSettingsDao conversationSettingsDao;

    public MessageService(UserDao userDao, GroupDao groupDao, MessageDao messageDao, SessionRegistry sessionRegistry) {
        this(userDao, groupDao, messageDao, null, null, sessionRegistry);
    }

    public MessageService(
            UserDao userDao,
            GroupDao groupDao,
            MessageDao messageDao,
            MessageStatusDao messageStatusDao,
            ReactionDao reactionDao,
            SessionRegistry sessionRegistry) {
        this.userDao = userDao;
        this.groupDao = groupDao;
        this.messageDao = messageDao;
        this.messageStatusDao = messageStatusDao;
        this.reactionDao = reactionDao;
        this.sessionRegistry = sessionRegistry;
    }

    public void setAttachmentSupport(AttachmentDao attachmentDao, AttachmentService attachmentService) {
        this.attachmentDao = attachmentDao;
        this.attachmentService = attachmentService;
    }

    public void setPeopleSearchSupport(BlockDao blockDao, ConversationSettingsDao conversationSettingsDao) {
        this.blockDao = blockDao;
        this.conversationSettingsDao = conversationSettingsDao;
    }

    public Message sendDirectMessage(User sender, String recipientUsername, String content) throws SQLException {
        return sendDirectMessage(sender, recipientUsername, content, null);
    }

    public Message sendDirectMessage(User sender, String recipientUsername, String content, String clientMsgId)
            throws SQLException {
        return sendDirectMessage(sender, recipientUsername, content, clientMsgId, null);
    }

    public Message sendDirectMessage(User sender, String recipientUsername, String content, String clientMsgId, Long replyToId)
            throws SQLException {
        return sendDirectMessage(sender, recipientUsername, content, clientMsgId, replyToId, null);
    }

    public Message sendDirectMessage(
            User sender, String recipientUsername, String content, String clientMsgId, Long replyToId, String attachmentId)
            throws SQLException {
        User recipient = userDao.findByUsername(recipientUsername)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "User not found: " + recipientUsername));
        if (blockDao != null && blockDao.isBlockedEitherWay(sender.getId(), recipient.getId())) {
            throw new ServiceException(ErrorCodes.BLOCKED, "Message could not be delivered");
        }

        if (replyToId != null) {
            Message target = messageDao.findById(replyToId)
                    .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Referenced message not found"));
            boolean sameDirectConv = target.getGroupId() == null
                    && target.getReceiverId() != null
                    && ((target.getSenderId() == sender.getId() && target.getReceiverId() == recipient.getId())
                    || (target.getSenderId() == recipient.getId() && target.getReceiverId() == sender.getId()));
            if (!sameDirectConv) {
                throw new ServiceException(ErrorCodes.FORBIDDEN, "Referenced message does not belong to this conversation");
            }
        }

        String normalizedClientId = (clientMsgId != null && !clientMsgId.isBlank()) ? clientMsgId : null;
        if (normalizedClientId != null) {
            Optional<Message> existing = messageDao.findBySenderAndClientMsgId(sender.getId(), normalizedClientId);
            if (existing.isPresent()) {
                return existing.get();
            }
        }

        if (attachmentId != null && attachmentDao != null) {
            AttachmentDao.AttachStatus status = attachmentDao.markAttached(attachmentId, sender.getId());
            switch (status) {
                case NOT_FOUND -> throw new ServiceException(ErrorCodes.NOT_FOUND, "Attachment not found");
                case FORBIDDEN -> throw new ServiceException(ErrorCodes.FORBIDDEN, "Attachment belongs to another user");
                case GONE -> throw new ServiceException(ErrorCodes.GONE, "Attachment has been deleted");
                case ALREADY_ATTACHED -> throw new ServiceException(ErrorCodes.FORBIDDEN, "Attachment is already attached");
                case OK -> { }
            }
        }

        // Store first, then deliver; handle concurrent duplicate client_msg_id race via unique index
        Message saved;
        try {
            saved = messageDao.saveDirectMessage(
                    sender.getId(),
                    sender.getUsername(),
                    recipient.getId(),
                    content,
                    false,
                    normalizedClientId,
                    replyToId,
                    attachmentId
            );
        } catch (SQLException e) {
            if (normalizedClientId != null && MessageDao.isUniqueConstraintViolation(e)) {
                return messageDao.findBySenderAndClientMsgId(sender.getId(), normalizedClientId)
                        .orElseThrow(() -> e);
            }
            throw e;
        }

        if (conversationSettingsDao != null && recipient.isUnarchiveOnMessage()) {
            conversationSettingsDao.unarchiveIfArchived(
                    recipient.getId(), Commands.CONV_USER_PREFIX + sender.getUsername());
        }

        Optional<ClientHandler> recipientHandler = sessionRegistry.get(recipientUsername);
        if (recipientHandler.isPresent()) {
            recipientHandler.get().send(formatDirectMessageEvent(saved));
            messageDao.markDelivered(saved.getId());
        }
        return saved;
    }

    public void deliverUndeliveredMessages(User user, ClientHandler handler) throws SQLException {
        List<Message> pending = messageDao.findUndeliveredDirectMessages(user.getId());
        if (pending.isEmpty()) {
            return;
        }
        List<Long> deliveredIds = new ArrayList<>(pending.size());
        for (Message msg : pending) {
            handler.send(formatDirectMessageEvent(msg));
            deliveredIds.add(msg.getId());
        }
        messageDao.markAllDirectDelivered(deliveredIds);
    }

    public List<Message> getDirectHistory(User requester, String otherUsername, int limit) throws SQLException {
        User otherUser = userDao.findByUsername(otherUsername)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "User not found: " + otherUsername));
        List<Message> history = messageDao.findDirectHistory(requester.getId(), otherUser.getId(), limit);
        enrichHistory(history, requester.getId(), otherUser.getId(), null);
        return history;
    }

    public List<Message> getGroupHistory(User requester, String groupName, int limit) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
        if (!groupDao.isMember(group.getId(), requester.getId())) {
            throw new ServiceException(ErrorCodes.NOT_A_MEMBER, "You are not a member of group: " + groupName);
        }
        List<Message> history = messageDao.findGroupHistory(group.getId(), requester.getId(), limit);
        enrichHistory(history, requester.getId(), null, group.getId());
        return history;
    }

    private void enrichHistory(List<Message> history, int requesterId, Integer otherDirectUserId, Integer groupId)
            throws SQLException {
        if (history.isEmpty()) {
            return;
        }
        List<Long> allIds = new ArrayList<>(history.size());
        List<Long> ownIds = new ArrayList<>();
        for (Message m : history) {
            allIds.add(m.getId());
            if (m.getSenderId() == requesterId && !m.isDeleted()) {
                ownIds.add(m.getId());
            }
        }
        if (reactionDao != null) {
            Map<Long, List<Message.ReactionSummary>> reactionsByMsg = reactionDao.findReactionsForMessages(allIds, requesterId);
            for (Message m : history) {
                List<Message.ReactionSummary> rx = reactionsByMsg.get(m.getId());
                if (rx != null && !m.isDeleted()) {
                    m.setReactions(rx);
                }
            }
        }
        if (messageStatusDao != null && !ownIds.isEmpty()) {
            if (otherDirectUserId != null) {
                Map<Long, String> statuses = messageStatusDao.findDirectStatuses(ownIds, otherDirectUserId);
                for (Message m : history) {
                    if (m.getSenderId() == requesterId && !m.isDeleted()) {
                        m.setStatus(statuses.getOrDefault(m.getId(), "sent"));
                    }
                }
            } else if (groupId != null) {
                for (Message m : history) {
                    if (m.getSenderId() == requesterId && !m.isDeleted()) {
                        MessageStatusDao.GroupCounts counts = messageStatusDao.findGroupCounts(m.getId(), groupId, requesterId);
                        m.setDeliveredCount(counts.deliveredCount());
                        m.setReadCount(counts.readCount());
                        m.setMemberCount(counts.memberCount());
                    }
                }
            }
        }
    }

    public void requireConversationAccess(User requester, long messageId) throws SQLException {
        Message msg = messageDao.findById(messageId)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Message not found"));
        if (msg.getGroupId() != null) {
            if (!groupDao.isMember(msg.getGroupId(), requester.getId())) {
                throw new ServiceException(ErrorCodes.NOT_A_MEMBER, "You are not a member of that group");
            }
        } else if (msg.getSenderId() != requester.getId()
                && (msg.getReceiverId() == null || msg.getReceiverId() != requester.getId())) {
            throw new ServiceException(ErrorCodes.FORBIDDEN, "You do not have access to that conversation");
        }
    }

    public Message editMessage(User requester, long messageId, String newContent) throws SQLException {
        Message msg = messageDao.findById(messageId)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Message not found"));
        if (msg.getSenderId() != requester.getId()) {
            throw new ServiceException(ErrorCodes.NOT_OWNER, "You can only edit your own messages");
        }
        if (msg.isDeleted()) {
            throw new ServiceException(ErrorCodes.GONE, "Cannot edit a deleted message");
        }
        if (newContent.equals(msg.getContent())) {
            return msg;
        }
        java.time.Instant editedAt = java.time.Instant.now();
        messageDao.editMessage(messageId, newContent, editedAt);
        broadcastMessageUpdate(msg, requester, true, newContent, editedAt);
        return messageDao.findById(messageId).orElse(msg);
    }

    public java.time.Instant deleteMessage(User requester, long messageId) throws SQLException {
        Message msg = messageDao.findById(messageId)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Message not found"));
        if (msg.getSenderId() != requester.getId()) {
            throw new ServiceException(ErrorCodes.NOT_OWNER, "You can only delete your own messages");
        }
        if (msg.isDeleted()) {
            throw new ServiceException(ErrorCodes.GONE, "Message was already deleted");
        }
        java.time.Instant deletedAt = java.time.Instant.now();
        messageDao.softDeleteMessage(messageId, deletedAt);
        if (msg.getAttachmentId() != null && attachmentService != null) {
            attachmentService.deleteAttachment(msg.getAttachmentId());
        }
        if (reactionDao != null) {
            reactionDao.deleteAllForMessage(messageId);
        }
        broadcastMessageUpdate(msg, requester, false, null, deletedAt);
        if (msg.getGroupId() != null && groupDao.removePin(msg.getGroupId(), messageId)) {
            groupDao.findById(msg.getGroupId()).ifPresent(grp -> {
                String pinEvt = JsonCodec.eventGroupUpdate(
                        grp.getName(), "PINS_CHANGED", requester.getUsername(), null, null, null, null);
                try {
                    for (String member : groupDao.findMemberUsernames(grp.getId())) {
                        sessionRegistry.get(member).ifPresent(h -> h.send(pinEvt));
                    }
                } catch (SQLException ignored) {
                }
            });
        }
        return deletedAt;
    }

    public void markDelivered(User recipient, List<Long> messageIds) throws SQLException {
        if (messageStatusDao == null || messageIds == null || messageIds.isEmpty()) {
            return;
        }
        List<Message> messages = messageDao.findByIds(messageIds);
        Map<String, List<Long>> directBySender = new LinkedHashMap<>();
        Map<Integer, Group> groupCache = new LinkedHashMap<>();

        for (Message msg : messages) {
            if (msg.getGroupId() != null) {
                if (!groupDao.isMember(msg.getGroupId(), recipient.getId())) {
                    throw new ServiceException(ErrorCodes.FORBIDDEN, "You are not a member of that conversation");
                }
            } else if (msg.getSenderId() != recipient.getId()
                    && (msg.getReceiverId() == null || msg.getReceiverId() != recipient.getId())) {
                throw new ServiceException(ErrorCodes.FORBIDDEN, "You do not have access to that conversation");
            }

            if (msg.getSenderId() == recipient.getId() || msg.isDeleted()) {
                continue;
            }

            boolean changed = messageStatusDao.upsertDelivered(msg.getId(), recipient.getId());
            if (!changed) {
                continue;
            }
            if (msg.getGroupId() == null) {
                if (!msg.isDelivered()) {
                    messageDao.markDelivered(msg.getId());
                }
                directBySender.computeIfAbsent(msg.getSenderUsername(), k -> new ArrayList<>()).add(msg.getId());
            } else {
                Group group = groupCache.get(msg.getGroupId());
                if (group == null) {
                    group = groupDao.findById(msg.getGroupId()).orElse(null);
                    if (group != null) {
                        groupCache.put(msg.getGroupId(), group);
                    }
                }
                if (group != null) {
                    MessageStatusDao.GroupCounts counts =
                            messageStatusDao.findGroupCounts(msg.getId(), group.getId(), msg.getSenderId());
                    String event = JsonCodec.eventGroupReceipt(
                            Commands.CONV_GROUP_PREFIX + group.getName(),
                            msg.getId(), counts.deliveredCount(), counts.readCount(), counts.memberCount());
                    sessionRegistry.get(msg.getSenderUsername()).ifPresent(h -> h.send(event));
                }
            }
        }

        for (Map.Entry<String, List<Long>> entry : directBySender.entrySet()) {
            if (blockDao != null) {
                User senderUser = userDao.findByUsername(entry.getKey()).orElse(null);
                if (senderUser != null && blockDao.isBlockedEitherWay(recipient.getId(), senderUser.getId())) {
                    continue;
                }
            }
            String event = JsonCodec.eventDirectReceipt(
                    Commands.CONV_USER_PREFIX + recipient.getUsername(), entry.getValue(), "DELIVERED");
            sessionRegistry.get(entry.getKey()).ifPresent(h -> h.send(event));
        }
    }

    public void markRead(User reader, String conversation, long upToMessageId) throws SQLException {
        if (messageStatusDao == null || conversation == null) {
            return;
        }
        boolean sendRead = userDao.isSendReadReceipts(reader.getId());

        if (conversation.startsWith(Commands.CONV_USER_PREFIX)) {
            String otherUsername = conversation.substring(Commands.CONV_USER_PREFIX.length());
            User other = userDao.findByUsername(otherUsername)
                    .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "User not found: " + otherUsername));
            List<Long> ids = messageDao.findDirectMessageIdsUpTo(other.getId(), reader.getId(), upToMessageId);
            if (ids.isEmpty()) {
                return;
            }
            List<Long> changed = new ArrayList<>();
            for (Long id : ids) {
                boolean updated = sendRead
                        ? messageStatusDao.upsertRead(id, reader.getId())
                        : messageStatusDao.upsertDelivered(id, reader.getId());
                if (updated) {
                    changed.add(id);
                }
            }
            if (!changed.isEmpty()) {
                boolean blocked = blockDao != null && blockDao.isBlockedEitherWay(reader.getId(), other.getId());
                if (!blocked) {
                    String event = JsonCodec.eventDirectReceipt(
                            Commands.CONV_USER_PREFIX + reader.getUsername(),
                            changed,
                            sendRead ? "READ" : "DELIVERED");
                    sessionRegistry.get(other.getUsername()).ifPresent(h -> h.send(event));
                }
            }
        } else if (conversation.startsWith(Commands.CONV_GROUP_PREFIX)) {
            String groupName = conversation.substring(Commands.CONV_GROUP_PREFIX.length());
            Group group = groupDao.findByName(groupName)
                    .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
            Instant joinedAt = groupDao.findJoinedAt(group.getId(), reader.getId())
                    .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_A_MEMBER, "You are not a member of group: " + groupName));
            List<Long> ids = messageDao.findGroupMessageIdsUpTo(group.getId(), reader.getId(), joinedAt, upToMessageId);
            if (ids.isEmpty()) {
                return;
            }
            List<Message> msgs = messageDao.findByIds(ids);
            for (Message msg : msgs) {
                boolean updated = sendRead
                        ? messageStatusDao.upsertRead(msg.getId(), reader.getId())
                        : messageStatusDao.upsertDelivered(msg.getId(), reader.getId());
                if (updated) {
                    MessageStatusDao.GroupCounts counts =
                            messageStatusDao.findGroupCounts(msg.getId(), group.getId(), msg.getSenderId());
                    String event = JsonCodec.eventGroupReceipt(
                            conversation, msg.getId(),
                            counts.deliveredCount(), counts.readCount(), counts.memberCount());
                    sessionRegistry.get(msg.getSenderUsername()).ifPresent(h -> h.send(event));
                }
            }
        } else {
            throw new ServiceException(ErrorCodes.BAD_REQUEST, "Invalid conversation: " + conversation);
        }
    }

    public void react(User requester, long messageId, String emoji, boolean on) throws SQLException {
        if (reactionDao == null) {
            return;
        }
        Message msg = messageDao.findById(messageId)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Message not found"));
        requireConversationAccess(requester, messageId);
        if (msg.isDeleted()) {
            throw new ServiceException(ErrorCodes.GONE, "Cannot react to a deleted message");
        }
        boolean changed = on
                ? reactionDao.addReaction(messageId, requester.getId(), emoji)
                : reactionDao.removeReaction(messageId, requester.getId(), emoji);
        if (!changed) {
            return;
        }
        if (msg.getGroupId() != null) {
            Group group = groupDao.findById(msg.getGroupId()).orElse(null);
            if (group == null) {
                return;
            }
            String conv = Commands.CONV_GROUP_PREFIX + group.getName();
            String event = JsonCodec.eventReaction(conv, messageId, requester.getUsername(), emoji, on);
            for (String member : groupDao.findMemberUsernames(group.getId())) {
                sessionRegistry.get(member).ifPresent(h -> h.send(event));
            }
        } else if (msg.getReceiverId() != null) {
            int otherUserId = msg.getSenderId() == requester.getId() ? msg.getReceiverId() : msg.getSenderId();
            User other = userDao.findById(otherUserId).orElse(null);
            if (other != null) {
                boolean blocked = blockDao != null && blockDao.isBlockedEitherWay(requester.getId(), other.getId());
                if (!blocked) {
                    String eventForOther = JsonCodec.eventReaction(
                            Commands.CONV_USER_PREFIX + requester.getUsername(), messageId, requester.getUsername(), emoji, on);
                    sessionRegistry.get(other.getUsername()).ifPresent(h -> h.send(eventForOther));
                }

                String eventForSelf = JsonCodec.eventReaction(
                        Commands.CONV_USER_PREFIX + other.getUsername(), messageId, requester.getUsername(), emoji, on);
                sessionRegistry.get(requester.getUsername()).ifPresent(h -> h.send(eventForSelf));
            }
        }
    }

    private void broadcastMessageUpdate(Message msg, User requester, boolean edited, String newContent, java.time.Instant at)
            throws SQLException {
        if (msg.getGroupId() != null) {
            Group group = groupDao.findById(msg.getGroupId()).orElse(null);
            if (group == null) {
                return;
            }
            String conv = Commands.CONV_GROUP_PREFIX + group.getName();
            String event = edited
                    ? JsonCodec.eventMessageEdited(msg.getId(), conv, newContent, at)
                    : JsonCodec.eventMessageDeleted(msg.getId(), conv, at);
            for (String member : groupDao.findMemberUsernames(group.getId())) {
                if (member.equals(requester.getUsername())) {
                    continue;
                }
                sessionRegistry.get(member).ifPresent(h -> h.send(event));
            }
        } else if (msg.getReceiverId() != null) {
            int otherUserId = msg.getSenderId() == requester.getId() ? msg.getReceiverId() : msg.getSenderId();
            userDao.findById(otherUserId).ifPresent(other -> {
                String convForOther = Commands.CONV_USER_PREFIX + requester.getUsername();
                String event = edited
                        ? JsonCodec.eventMessageEdited(msg.getId(), convForOther, newContent, at)
                        : JsonCodec.eventMessageDeleted(msg.getId(), convForOther, at);
                sessionRegistry.get(other.getUsername()).ifPresent(h -> h.send(event));
            });
        }
    }

    public List<MessageDao.SearchHit> searchMessages(
            User requester, String conversation, String query, Instant from, Instant to, int limit, Long beforeId)
            throws SQLException {
        Integer targetDirectUserId = null;
        Integer targetGroupId = null;
        if (conversation != null && !conversation.isBlank()) {
            if (conversation.startsWith(Commands.CONV_USER_PREFIX)) {
                String other = conversation.substring(Commands.CONV_USER_PREFIX.length());
                User u = userDao.findByUsername(other)
                        .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "User not found: " + other));
                targetDirectUserId = u.getId();
            } else if (conversation.startsWith(Commands.CONV_GROUP_PREFIX)) {
                String grpName = conversation.substring(Commands.CONV_GROUP_PREFIX.length());
                Group g = groupDao.findByName(grpName)
                        .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + grpName));
                targetGroupId = g.getId();
            }
        }
        List<MessageDao.SearchHit> hits = messageDao.searchMessages(
                requester.getId(), targetDirectUserId, targetGroupId, query, from, to, beforeId, limit);
        log.info("Message search by userId={} scoped={} results={}",
                requester.getId(), conversation != null && !conversation.isBlank(), hits.size());
        return hits;
    }

    public static String formatDirectMessageEvent(Message msg) {
        return JsonCodec.eventMessage(msg, Commands.CONV_USER_PREFIX + msg.getSenderUsername());
    }
}
