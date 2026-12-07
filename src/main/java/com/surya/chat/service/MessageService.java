package com.surya.chat.service;

import com.surya.chat.dao.GroupDao;
import com.surya.chat.dao.MessageDao;
import com.surya.chat.dao.UserDao;
import com.surya.chat.model.Group;
import com.surya.chat.model.Message;
import com.surya.chat.model.User;
import com.surya.chat.network.ClientHandler;
import com.surya.chat.network.SessionRegistry;
import com.surya.chat.protocol.Commands;
import com.surya.chat.protocol.ProtocolParser;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Handles one-on-one message persistence, real-time delivery, offline delivery, and history retrieval.
 */
public class MessageService {

    private final UserDao userDao;
    private final GroupDao groupDao;
    private final MessageDao messageDao;
    private final SessionRegistry sessionRegistry;

    public MessageService(UserDao userDao, GroupDao groupDao, MessageDao messageDao, SessionRegistry sessionRegistry) {
        this.userDao = userDao;
        this.groupDao = groupDao;
        this.messageDao = messageDao;
        this.sessionRegistry = sessionRegistry;
    }

    public Message sendDirectMessage(User sender, String recipientUsername, String content) throws SQLException {
        User recipient = userDao.findByUsername(recipientUsername)
                .orElseThrow(() -> new IllegalArgumentException("User not found: " + recipientUsername));

        // Store first, then deliver
        Message saved = messageDao.saveDirectMessage(
                sender.getId(),
                sender.getUsername(),
                recipient.getId(),
                content,
                false
        );

        Optional<ClientHandler> recipientHandler = sessionRegistry.get(recipientUsername);
        if (recipientHandler.isPresent()) {
            String wireLine = formatDirectMessage(saved);
            recipientHandler.get().send(wireLine);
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
            handler.send(formatDirectMessage(msg));
            deliveredIds.add(msg.getId());
        }
        messageDao.markAllDirectDelivered(deliveredIds);
    }

    public List<Message> getHistory(User requester, String targetName, int limit) throws SQLException {
        Optional<User> otherUser = userDao.findByUsername(targetName);
        if (otherUser.isPresent()) {
            return messageDao.findDirectHistory(requester.getId(), otherUser.get().getId(), limit);
        }

        Optional<Group> groupOpt = groupDao.findByName(targetName);
        if (groupOpt.isPresent()) {
            Group group = groupOpt.get();
            if (!groupDao.isMember(group.getId(), requester.getId())) {
                throw new IllegalArgumentException("You are not a member of group: " + targetName);
            }
            return messageDao.findGroupHistory(group.getId(), requester.getId(), limit);
        }

        throw new IllegalArgumentException("User or group not found: " + targetName);
    }

    public static String formatDirectMessage(Message msg) {
        return Commands.MSG
                + Commands.DELIMITER + msg.getSenderUsername()
                + Commands.DELIMITER + ProtocolParser.escapeText(msg.getContent())
                + Commands.DELIMITER + msg.getSentAt();
    }

    public static String formatHistoryEntry(Message msg) {
        return Commands.HISTORY
                + Commands.DELIMITER + msg.getSenderUsername()
                + Commands.DELIMITER + ProtocolParser.escapeText(msg.getContent())
                + Commands.DELIMITER + msg.getSentAt();
    }
}
