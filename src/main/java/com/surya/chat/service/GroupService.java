package com.surya.chat.service;

import com.surya.chat.dao.AttachmentDao;
import com.surya.chat.dao.BlockDao;
import com.surya.chat.dao.ConversationSettingsDao;
import com.surya.chat.dao.GroupDao;
import com.surya.chat.dao.MessageDao;
import com.surya.chat.dao.UserDao;
import com.surya.chat.model.Attachment;
import com.surya.chat.model.Group;
import com.surya.chat.model.Message;
import com.surya.chat.model.User;
import com.surya.chat.network.ClientHandler;
import com.surya.chat.network.SessionRegistry;
import com.surya.chat.protocol.Commands;
import com.surya.chat.protocol.ErrorCodes;
import com.surya.chat.protocol.JsonCodec;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Handles group creation, roles, membership, invite codes, pins, mute, info updates, and group messaging.
 */
public class GroupService {

    private static final Logger LOGGER = Logger.getLogger(GroupService.class.getName());
    private static final int MAX_PINS_PER_GROUP = 5;

    private final GroupDao groupDao;
    private final MessageDao messageDao;
    private final UserDao userDao;
    private final SessionRegistry sessionRegistry;
    private final ConcurrentHashMap<Integer, Object> groupLocks = new ConcurrentHashMap<>();
    private AttachmentDao attachmentDao;
    private AttachmentService attachmentService;
    private BlockDao blockDao;
    private ConversationSettingsDao conversationSettingsDao;

    public GroupService(GroupDao groupDao, MessageDao messageDao, SessionRegistry sessionRegistry) {
        this(groupDao, messageDao, null, sessionRegistry);
    }

    public GroupService(GroupDao groupDao, MessageDao messageDao, UserDao userDao, SessionRegistry sessionRegistry) {
        this.groupDao = groupDao;
        this.messageDao = messageDao;
        this.userDao = userDao;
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

    private Object lockFor(int groupId) {
        return groupLocks.computeIfAbsent(groupId, k -> new Object());
    }

    public Group createGroup(User creator, String groupName) throws SQLException {
        if (groupName == null || groupName.isBlank() || groupName.length() > 50) {
            throw new ServiceException(ErrorCodes.BAD_REQUEST, "Group name must be between 1 and 50 characters");
        }
        if (groupDao.findByName(groupName).isPresent()) {
            throw new ServiceException(ErrorCodes.GROUP_EXISTS, "Group already exists: " + groupName);
        }
        return groupDao.createGroup(groupName, creator.getId());
    }

    public void joinGroup(User user, String groupName) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
        synchronized (lockFor(group.getId())) {
            if (!groupDao.addMember(group.getId(), user.getId())) {
                throw new ServiceException(ErrorCodes.BAD_REQUEST, "Already a member of group: " + groupName);
            }
            broadcastGroupUpdateExcept(group.getId(), user.getUsername(), JsonCodec.eventGroupUpdate(
                    group.getName(), "MEMBER_ADDED", user.getUsername(), GroupDao.ROLE_MEMBER, null, null, null));
        }
    }

    public Group joinByCode(User user, String code) throws SQLException {
        Group group = groupDao.findByInviteCode(code)
                .orElseThrow(() -> new ServiceException(ErrorCodes.INVALID_CODE, "Invalid invite code"));
        synchronized (lockFor(group.getId())) {
            boolean added = groupDao.addMember(group.getId(), user.getId());
            if (added) {
                LOGGER.info("User id=" + user.getId() + " joined group id=" + group.getId() + " by invite code");
                broadcastGroupUpdateExcept(group.getId(), user.getUsername(), JsonCodec.eventGroupUpdate(
                        group.getName(), "MEMBER_ADDED", user.getUsername(), GroupDao.ROLE_MEMBER, null, null, null));
            }
            return group;
        }
    }

    public void requireMembership(User user, String groupName) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
        if (!groupDao.isMember(group.getId(), user.getId())) {
            throw new ServiceException(ErrorCodes.NOT_A_MEMBER, "You are not a member of group: " + groupName);
        }
    }

    public void requireAdmin(User user, String groupName) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
        String role = groupDao.getRole(group.getId(), user.getId())
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_A_MEMBER, "You are not a member of group: " + groupName));
        if (!GroupDao.ROLE_ADMIN.equals(role)) {
            throw new ServiceException(ErrorCodes.NOT_ADMIN, "Only group admins can perform this action");
        }
    }

    public void addMember(User admin, String groupName, String targetUsername) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
        requireAdmin(admin, groupName);
        User target = findUser(targetUsername);
        if (isBlocked(admin.getId(), target.getId())) {
            throw new ServiceException(ErrorCodes.BLOCKED, "Cannot add a blocked user");
        }
        synchronized (lockFor(group.getId())) {
            if (!groupDao.addMember(group.getId(), target.getId())) {
                return; // idempotent if already member
            }
            broadcastGroupUpdate(group.getId(), JsonCodec.eventGroupUpdate(
                    group.getName(), "MEMBER_ADDED", target.getUsername(), GroupDao.ROLE_MEMBER, null, null, null));
        }
    }

    public void removeMember(User admin, String groupName, String targetUsername) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
        requireAdmin(admin, groupName);
        User target = findUser(targetUsername);
        synchronized (lockFor(group.getId())) {
            GroupDao.LeaveOrRemoveResult result = groupDao.removeMemberTransactional(group.getId(), target.getId(), false);
            switch (result) {
                case NOT_A_MEMBER -> throw new ServiceException(ErrorCodes.NOT_A_MEMBER,
                        "User '" + targetUsername + "' is not a member of group: " + groupName);
                case LAST_ADMIN -> throw new ServiceException(ErrorCodes.LAST_ADMIN,
                        "Cannot remove the last admin from group: " + groupName);
                case REMOVED, GROUP_DELETED -> {
                    String event = JsonCodec.eventGroupUpdate(
                            group.getName(), "MEMBER_REMOVED", target.getUsername(), null, null, null, null);
                    broadcastGroupUpdate(group.getId(), event);
                    sessionRegistry.get(target.getUsername()).ifPresent(h -> h.send(event));
                }
            }
        }
    }

    public void leaveGroup(User user, String groupName) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
        synchronized (lockFor(group.getId())) {
            List<Attachment> groupAttachments = (attachmentDao != null && attachmentService != null)
                    ? attachmentDao.findAttachmentsInGroup(group.getId())
                    : List.of();
            GroupDao.LeaveOrRemoveResult result = groupDao.removeMemberTransactional(group.getId(), user.getId(), true);
            switch (result) {
                case NOT_A_MEMBER -> throw new ServiceException(ErrorCodes.NOT_A_MEMBER,
                        "Not a member of group: " + groupName);
                case LAST_ADMIN -> throw new ServiceException(ErrorCodes.LAST_ADMIN,
                        "You are the last admin. Promote another member before leaving.");
                case REMOVED -> {
                    String event = JsonCodec.eventGroupUpdate(
                            group.getName(), "MEMBER_LEFT", user.getUsername(), null, null, null, null);
                    broadcastGroupUpdate(group.getId(), event);
                }
                case GROUP_DELETED -> {
                    if (attachmentService != null) {
                        for (Attachment att : groupAttachments) {
                            attachmentService.deleteAttachment(att.id());
                        }
                    }
                }
            }
        }
    }

    public void setRole(User admin, String groupName, String targetUsername, String newRole) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
        requireAdmin(admin, groupName);
        User target = findUser(targetUsername);
        synchronized (lockFor(group.getId())) {
            GroupDao.RoleChangeResult result = groupDao.setRoleTransactional(group.getId(), target.getId(), newRole);
            switch (result) {
                case NOT_A_MEMBER -> throw new ServiceException(ErrorCodes.NOT_A_MEMBER,
                        "User '" + targetUsername + "' is not a member of group: " + groupName);
                case LAST_ADMIN -> throw new ServiceException(ErrorCodes.LAST_ADMIN,
                        "Cannot demote the last admin of group: " + groupName);
                case NO_CHANGE -> {
                }
                case UPDATED -> broadcastGroupUpdate(group.getId(), JsonCodec.eventGroupUpdate(
                        group.getName(), "ROLE_CHANGED", target.getUsername(), newRole, null, null, null));
            }
        }
    }

    public List<Group.MemberInfo> getMembers(User requester, String groupName) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
        if (!groupDao.isMember(group.getId(), requester.getId())) {
            throw new ServiceException(ErrorCodes.NOT_A_MEMBER, "You are not a member of group: " + groupName);
        }
        List<GroupDao.MemberRow> rows = groupDao.findMembersWithRoles(group.getId());
        List<Group.MemberInfo> result = new ArrayList<>(rows.size());
        for (GroupDao.MemberRow row : rows) {
            result.add(new Group.MemberInfo(row.username(), row.role(), sessionRegistry.get(row.username()).isPresent()));
        }
        return result;
    }

    public String getInviteCode(User admin, String groupName) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
        requireAdmin(admin, groupName);
        LOGGER.info("Invite code fetched for group id=" + group.getId() + " by user id=" + admin.getId());
        return group.getInviteCode();
    }

    public String regenerateInviteCode(User admin, String groupName) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
        requireAdmin(admin, groupName);
        String newCode = GroupDao.generateInviteCode();
        groupDao.updateInviteCode(group.getId(), newCode);
        LOGGER.info("Invite code regenerated for group id=" + group.getId() + " by user id=" + admin.getId());
        broadcastGroupUpdate(group.getId(), JsonCodec.eventGroupUpdate(
                group.getName(), "INVITE_REGENERATED", admin.getUsername(), null, null, null, null));
        return newCode;
    }

    public void pinMessage(User admin, String groupName, long messageId, boolean on) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
        requireAdmin(admin, groupName);
        if (on) {
            Message msg = messageDao.findById(messageId)
                    .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Message not found"));
            if (msg.getGroupId() == null || !msg.getGroupId().equals(group.getId())) {
                throw new ServiceException(ErrorCodes.FORBIDDEN, "Message does not belong to this group");
            }
            if (msg.isDeleted()) {
                throw new ServiceException(ErrorCodes.GONE, "Cannot pin a deleted message");
            }
            synchronized (lockFor(group.getId())) {
                if (groupDao.isPinned(group.getId(), messageId)) {
                    return;
                }
                if (groupDao.countPins(group.getId()) >= MAX_PINS_PER_GROUP) {
                    throw new ServiceException(ErrorCodes.PIN_LIMIT,
                            "Group already has the maximum of " + MAX_PINS_PER_GROUP + " pinned messages");
                }
                if (groupDao.addPin(group.getId(), messageId, admin.getId())) {
                    broadcastGroupUpdate(group.getId(), JsonCodec.eventGroupUpdate(
                            group.getName(), "PINS_CHANGED", admin.getUsername(), null, null, null, null));
                }
            }
        } else {
            synchronized (lockFor(group.getId())) {
                if (groupDao.removePin(group.getId(), messageId)) {
                    broadcastGroupUpdate(group.getId(), JsonCodec.eventGroupUpdate(
                            group.getName(), "PINS_CHANGED", admin.getUsername(), null, null, null, null));
                }
            }
        }
    }

    public List<Group.PinnedMessageInfo> getPins(User requester, String groupName) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
        if (!groupDao.isMember(group.getId(), requester.getId())) {
            throw new ServiceException(ErrorCodes.NOT_A_MEMBER, "You are not a member of group: " + groupName);
        }
        return groupDao.findPins(group.getId());
    }

    public void setMuted(User requester, String groupName, boolean muted) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
        if (!groupDao.isMember(group.getId(), requester.getId())) {
            throw new ServiceException(ErrorCodes.NOT_A_MEMBER, "You are not a member of group: " + groupName);
        }
        groupDao.updateMute(group.getId(), requester.getId(), muted);
        if (conversationSettingsDao != null) {
            conversationSettingsDao.upsert(
                    requester.getId(), Commands.CONV_GROUP_PREFIX + group.getName(), muted, null);
        }
    }

    public Group updateGroupInfo(User admin, String groupName, String newName, String newDescription) throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
        requireAdmin(admin, groupName);
        String targetName = (newName != null && !newName.isBlank()) ? newName : group.getName();
        String targetDesc = newDescription != null ? newDescription : group.getDescription();

        synchronized (lockFor(group.getId())) {
            if (!targetName.equals(group.getName()) && groupDao.findByName(targetName).isPresent()) {
                throw new ServiceException(ErrorCodes.GROUP_EXISTS, "Group already exists: " + targetName);
            }
            groupDao.updateGroupInfo(group.getId(), targetName, targetDesc);
            String oldName = targetName.equals(group.getName()) ? null : group.getName();
            if (oldName != null && conversationSettingsDao != null) {
                conversationSettingsDao.renameGroupConversation(oldName, targetName);
            }
            broadcastGroupUpdate(group.getId(), JsonCodec.eventGroupUpdate(
                    targetName, "INFO_CHANGED", admin.getUsername(), null, oldName, targetName, targetDesc));
            return new Group(group.getId(), targetName, group.getCreatedBy(), targetDesc, group.getInviteCode());
        }
    }

    public List<String> getUserGroups(User user) throws SQLException {
        return groupDao.findGroupNamesForUser(user.getId());
    }

    public List<Group.GroupSummary> getUserGroupSummaries(User user) throws SQLException {
        return groupDao.findUserGroupSummaries(user.getId());
    }

    public Message sendGroupMessage(User sender, String groupName, String content) throws SQLException {
        return sendGroupMessage(sender, groupName, content, null);
    }

    public Message sendGroupMessage(User sender, String groupName, String content, String clientMsgId)
            throws SQLException {
        return sendGroupMessage(sender, groupName, content, clientMsgId, null);
    }

    public Message sendGroupMessage(User sender, String groupName, String content, String clientMsgId, Long replyToId)
            throws SQLException {
        return sendGroupMessage(sender, groupName, content, clientMsgId, replyToId, null);
    }

    public Message sendGroupMessage(
            User sender, String groupName, String content, String clientMsgId, Long replyToId, String attachmentId)
            throws SQLException {
        Group group = groupDao.findByName(groupName)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
        if (!groupDao.isMember(group.getId(), sender.getId())) {
            throw new ServiceException(ErrorCodes.NOT_A_MEMBER, "You are not a member of group: " + groupName);
        }

        if (replyToId != null) {
            Message target = messageDao.findById(replyToId)
                    .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Referenced message not found"));
            java.time.Instant joinedAt = groupDao.findJoinedAt(group.getId(), sender.getId()).orElse(null);
            if (target.getGroupId() == null || !target.getGroupId().equals(group.getId())
                    || joinedAt == null || target.getSentAt().isBefore(joinedAt)) {
                throw new ServiceException(ErrorCodes.FORBIDDEN, "Referenced message is not accessible in this group");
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

        Message saved;
        try {
            saved = messageDao.saveGroupMessage(
                    sender.getId(),
                    sender.getUsername(),
                    group.getId(),
                    content,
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

        synchronized (lockFor(group.getId())) {
            String wireEvent = JsonCodec.eventMessage(saved, Commands.CONV_GROUP_PREFIX + group.getName());
            List<String> members = groupDao.findMemberUsernames(group.getId());
            for (String member : members) {
                if (member.equals(sender.getUsername())) {
                    continue;
                }
                if (conversationSettingsDao != null && userDao != null) {
                    userDao.findByUsername(member).ifPresent(u -> {
                        if (u.isUnarchiveOnMessage()) {
                            try {
                                conversationSettingsDao.unarchiveIfArchived(
                                        u.getId(), Commands.CONV_GROUP_PREFIX + group.getName());
                            } catch (SQLException ignored) {
                            }
                        }
                    });
                }
                Optional<ClientHandler> handler = sessionRegistry.get(member);
                handler.ifPresent(h -> h.send(wireEvent));
            }
        }
        return saved;
    }

    private User findUser(String username) throws SQLException {
        if (userDao == null) {
            throw new IllegalStateException("UserDao not configured on GroupService");
        }
        return userDao.findByUsername(username)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "User not found: " + username));
    }

    private boolean isBlocked(int userA, int userB) throws SQLException {
        return blockDao != null && blockDao.isBlockedEitherWay(userA, userB);
    }

    private void broadcastGroupUpdate(int groupId, String event) throws SQLException {
        broadcastGroupUpdateExcept(groupId, null, event);
    }

    private void broadcastGroupUpdateExcept(int groupId, String excludedUsername, String event) throws SQLException {
        for (String member : groupDao.findMemberUsernames(groupId)) {
            if (excludedUsername != null && excludedUsername.equals(member)) {
                continue;
            }
            sessionRegistry.get(member).ifPresent(h -> h.send(event));
        }
    }
}
