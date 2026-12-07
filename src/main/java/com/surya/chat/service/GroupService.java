package com.surya.chat.service;

import com.surya.chat.dao.GroupDao;
import com.surya.chat.dao.MessageDao;
import com.surya.chat.model.Group;
import com.surya.chat.model.Message;
import com.surya.chat.model.User;
import com.surya.chat.network.ClientHandler;
import com.surya.chat.network.SessionRegistry;
import com.surya.chat.protocol.Commands;
import com.surya.chat.protocol.ProtocolParser;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/**
 * Handles group creation, membership management, and group message broadcasting.
 */
public class GroupService {

    private final GroupDao groupDao;
    private final MessageDao messageDao;
    private final SessionRegistry sessionRegistry;

    public GroupService(GroupDao groupDao, MessageDao messageDao, SessionRegistry sessionRegistry) {
        this.groupDao = groupDao;
        this.messageDao = messageDao;
        this.sessionRegistry = sessionRegistry;
    }

    public Group createGroup(User creator, String groupName) throws SQLException {
        if (groupName == null || groupName.isBlank() || groupName.length() > 50) {
            throw new IllegalArgumentException("Group name must be between 1 and 50 characters");
        }
        if (groupDao.findByName(groupName).isPresent()) {
            throw new IllegalArgumentException("Group already exists: " + groupName);
        }
        return groupDao.createGroup(groupName, creator.getId());
    }

    public void joinGroup(User user, String groupName) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new IllegalArgumentException("Group not found: " + groupName));
        if (!groupDao.addMember(group.getId(), user.getId())) {
            throw new IllegalArgumentException("Already a member of group: " + groupName);
        }
    }

    public void leaveGroup(User user, String groupName) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new IllegalArgumentException("Group not found: " + groupName));
        if (!groupDao.removeMember(group.getId(), user.getId())) {
            throw new IllegalArgumentException("Not a member of group: " + groupName);
        }
    }

    public Message sendGroupMessage(User sender, String groupName, String content) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new IllegalArgumentException("Group not found: " + groupName));
        if (!groupDao.isMember(group.getId(), sender.getId())) {
            throw new IllegalArgumentException("You are not a member of group: " + groupName);
        }

        Message saved = messageDao.saveGroupMessage(
                sender.getId(),
                sender.getUsername(),
                group.getId(),
                content
        );

        String wireLine = Commands.GROUP_MSG
                + Commands.DELIMITER + group.getName()
                + Commands.DELIMITER + sender.getUsername()
                + Commands.DELIMITER + ProtocolParser.escapeText(content)
                + Commands.DELIMITER + saved.getSentAt();

        List<String> members = groupDao.findMemberUsernames(group.getId());
        for (String member : members) {
            if (member.equals(sender.getUsername())) {
                continue;
            }
            Optional<ClientHandler> handler = sessionRegistry.get(member);
            handler.ifPresent(h -> h.send(wireLine));
        }
        return saved;
    }

    public String buildUserGroupsResponse(User user) throws SQLException {
        List<String> groups = groupDao.findGroupNamesForUser(user.getId());
        return Commands.GROUPS + Commands.DELIMITER + String.join(",", groups);
    }
}
