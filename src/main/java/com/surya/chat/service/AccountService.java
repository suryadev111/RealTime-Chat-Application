package com.surya.chat.service;

import com.surya.chat.dao.AttachmentDao;
import com.surya.chat.dao.BlockDao;
import com.surya.chat.dao.ConversationSettingsDao;
import com.surya.chat.dao.GroupDao;
import com.surya.chat.dao.SessionDao;
import com.surya.chat.dao.UserDao;
import com.surya.chat.model.Attachment;
import com.surya.chat.model.Group;
import com.surya.chat.model.User;
import com.surya.chat.network.ClientHandler;
import com.surya.chat.network.RateLimiter;
import com.surya.chat.network.SessionRegistry;
import com.surya.chat.protocol.Commands;
import com.surya.chat.protocol.ErrorCodes;
import com.surya.chat.protocol.JsonCodec;
import com.surya.chat.util.PasswordUtil;

import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * Handles user search, profile, preferences, conversation settings, password changes,
 * and session management.
 */
public class AccountService {

    private static final Logger LOGGER = Logger.getLogger(AccountService.class.getName());

    public record SessionView(Instant createdAt, Instant lastSeenAt, String deviceLabel, boolean current) {
    }

    private final UserDao userDao;
    private final BlockDao blockDao;
    private final SessionDao sessionDao;
    private final ConversationSettingsDao settingsDao;
    private final GroupDao groupDao;
    private final AttachmentDao attachmentDao;
    private final SessionRegistry sessionRegistry;
    private final RateLimiter rateLimiter;

    public AccountService(
            UserDao userDao,
            BlockDao blockDao,
            SessionDao sessionDao,
            ConversationSettingsDao settingsDao,
            GroupDao groupDao,
            AttachmentDao attachmentDao,
            SessionRegistry sessionRegistry,
            RateLimiter rateLimiter) {
        this.userDao = userDao;
        this.blockDao = blockDao;
        this.sessionDao = sessionDao;
        this.settingsDao = settingsDao;
        this.groupDao = groupDao;
        this.attachmentDao = attachmentDao;
        this.sessionRegistry = sessionRegistry;
        this.rateLimiter = rateLimiter;
    }

    public List<User.SearchResult> searchUsers(User caller, String query, int limit) throws SQLException {
        int clamped = Math.max(1, Math.min(20, limit));
        List<User> found = userDao.searchUsers(caller.getId(), query, clamped);
        List<User.SearchResult> results = new ArrayList<>(found.size());
        for (User u : found) {
            boolean blockedByCaller = blockDao.isBlocked(caller.getId(), u.getId());
            boolean online = !blockedByCaller && sessionRegistry.get(u.getUsername()).isPresent();
            Instant lastSeen = blockedByCaller ? null : u.getLastSeenAt();
            results.add(new User.SearchResult(
                    u.getUsername(),
                    u.getDisplayName(),
                    u.getAvatarAttachmentId() != null && !u.getAvatarAttachmentId().isBlank(),
                    online,
                    lastSeen
            ));
        }
        return results;
    }

    public User.ProfileView getProfile(User caller, String targetUsername) throws SQLException {
        User target = userDao.findByUsername(targetUsername)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "User not found: " + targetUsername));
        boolean blocked = caller.getId() != target.getId() && blockDao.isBlockedEitherWay(caller.getId(), target.getId());
        boolean online = !blocked && sessionRegistry.get(target.getUsername()).isPresent();
        Instant lastSeen = blocked ? null : target.getLastSeenAt();
        return new User.ProfileView(
                target.getUsername(),
                target.getDisplayName(),
                blocked ? null : target.getBio(),
                blocked ? null : target.getAvatarAttachmentId(),
                online,
                lastSeen
        );
    }

    public User.ProfileView updateProfile(
            User caller, String displayName, String bio, String avatarAttachmentId, boolean clearAvatar)
            throws SQLException {
        User fresh = userDao.findById(caller.getId()).orElse(caller);
        String nextDisplay = displayName != null ? (displayName.isEmpty() ? null : displayName) : fresh.getDisplayName();
        String nextBio = bio != null ? (bio.isEmpty() ? null : bio) : fresh.getBio();
        String nextAvatar = fresh.getAvatarAttachmentId();
        if (clearAvatar && (avatarAttachmentId == null || avatarAttachmentId.isBlank())) {
            nextAvatar = null;
        } else if (avatarAttachmentId != null && !avatarAttachmentId.isBlank()) {
            Attachment att = attachmentDao.findById(avatarAttachmentId)
                    .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Avatar attachment not found"));
            if (att.uploaderId() != caller.getId()) {
                throw new ServiceException(ErrorCodes.FORBIDDEN, "Avatar belongs to another user");
            }
            if (att.deletedAt() != null) {
                throw new ServiceException(ErrorCodes.GONE, "Avatar attachment has been deleted");
            }
            if (!"image/jpeg".equals(att.mimeType()) && !"image/png".equals(att.mimeType())) {
                throw new ServiceException(ErrorCodes.BAD_REQUEST, "Avatar must be a JPEG or PNG image");
            }
            attachmentDao.markAttached(avatarAttachmentId, caller.getId());
            nextAvatar = avatarAttachmentId;
        }
        userDao.updateProfile(caller.getId(), nextDisplay, nextBio, nextAvatar);
        return getProfile(caller, caller.getUsername());
    }

    public User getPreferencesUser(User caller) throws SQLException {
        return userDao.findById(caller.getId()).orElse(caller);
    }

    public User updatePreferences(
            User caller,
            Boolean soundEnabled,
            Boolean desktopNotifications,
            Boolean notifyOnlyMentionsOrDMs,
            Boolean sendReadReceipts,
            Boolean unarchiveOnMessage) throws SQLException {
        User fresh = userDao.findById(caller.getId()).orElse(caller);
        boolean nextSound = soundEnabled != null ? soundEnabled : fresh.isSoundEnabled();
        boolean nextDesktop = desktopNotifications != null ? desktopNotifications : fresh.isDesktopNotifications();
        boolean nextMentions = notifyOnlyMentionsOrDMs != null ? notifyOnlyMentionsOrDMs : fresh.isNotifyOnlyMentionsOrDMs();
        boolean nextUnarchive = unarchiveOnMessage != null ? unarchiveOnMessage : fresh.isUnarchiveOnMessage();
        userDao.updatePreferences(caller.getId(), nextSound, nextDesktop, nextMentions, nextUnarchive);
        if (sendReadReceipts != null) {
            userDao.updateSendReadReceipts(caller.getId(), sendReadReceipts);
        }
        return userDao.findById(caller.getId()).orElse(fresh);
    }

    public ConversationSettingsDao.ConversationSetting setConversationSettings(
            User caller, String conversation, Boolean muted, Boolean archived) throws SQLException {
        if (conversation.startsWith(Commands.CONV_USER_PREFIX)) {
            String other = conversation.substring(Commands.CONV_USER_PREFIX.length());
            userDao.findByUsername(other)
                    .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "User not found: " + other));
        } else if (conversation.startsWith(Commands.CONV_GROUP_PREFIX)) {
            String groupName = conversation.substring(Commands.CONV_GROUP_PREFIX.length());
            Group group = groupDao.findByName(groupName)
                    .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
            if (!groupDao.isMember(group.getId(), caller.getId())) {
                throw new ServiceException(ErrorCodes.NOT_A_MEMBER, "You are not a member of group: " + groupName);
            }
            if (muted != null) {
                groupDao.updateMute(group.getId(), caller.getId(), muted);
            }
        }
        ConversationSettingsDao.ConversationSetting updated =
                settingsDao.upsert(caller.getId(), conversation, muted, archived);
        sessionRegistry.get(caller.getUsername()).ifPresent(h ->
                h.send(JsonCodec.eventConversationSettings(updated)));
        return updated;
    }

    public List<ConversationSettingsDao.ConversationSetting> getConversationSettings(User caller) throws SQLException {
        return settingsDao.findAllForUser(caller.getId());
    }

    public int changePassword(
            User caller,
            String remoteAddress,
            String currentTokenHash,
            ClientHandler currentHandler,
            String oldPassword,
            String newPassword) throws SQLException {
        long lockout = rateLimiter.checkLoginLockoutSeconds(remoteAddress, caller.getUsername());
        if (lockout > 0) {
            throw new ServiceException(ErrorCodes.RATE_LIMITED,
                    "Too many failed password attempts. Try again in " + lockout + " seconds.");
        }
        User fresh = userDao.findById(caller.getId()).orElse(caller);
        if (!PasswordUtil.verify(oldPassword, fresh.getPasswordHash())) {
            long triggered = rateLimiter.recordLoginFailure(remoteAddress, caller.getUsername());
            if (triggered > 0) {
                throw new ServiceException(ErrorCodes.RATE_LIMITED,
                        "Too many failed password attempts. Locked out for " + triggered + " seconds.");
            }
            throw new ServiceException(ErrorCodes.WRONG_PASSWORD, "Current password is incorrect");
        }
        rateLimiter.recordLoginSuccess(remoteAddress);
        String nextHash = PasswordUtil.hash(newPassword);
        userDao.updatePasswordHash(caller.getId(), nextHash);
        int revoked = sessionDao.deleteAllForUserExcept(caller.getId(), currentTokenHash);
        disconnectOtherHandlerIfPresent(caller.getUsername(), currentHandler, "Password changed");
        LOGGER.info("Password changed for userId=" + caller.getId() + ", revokedOtherSessions=" + revoked);
        return revoked;
    }

    public int logoutOtherSessions(User caller, String currentTokenHash, ClientHandler currentHandler)
            throws SQLException {
        int revoked = sessionDao.deleteAllForUserExcept(caller.getId(), currentTokenHash);
        disconnectOtherHandlerIfPresent(caller.getUsername(), currentHandler, "Logged out from another session");
        LOGGER.info("Logged out other sessions for userId=" + caller.getId() + ", count=" + revoked);
        return revoked;
    }

    public List<SessionView> listSessions(User caller, String currentTokenHash) throws SQLException {
        List<SessionDao.SessionRecord> rows = sessionDao.findByUserId(caller.getId());
        List<SessionView> views = new ArrayList<>(rows.size());
        for (SessionDao.SessionRecord r : rows) {
            views.add(new SessionView(
                    r.createdAt(),
                    r.lastSeenAt(),
                    r.deviceLabel(),
                    currentTokenHash != null && currentTokenHash.equals(r.tokenHash())
            ));
        }
        return views;
    }

    private void disconnectOtherHandlerIfPresent(String username, ClientHandler currentHandler, String reason) {
        sessionRegistry.get(username).ifPresent(existing -> {
            if (existing != currentHandler) {
                existing.send(JsonCodec.eventSessionRevoked(reason));
                existing.close();
            }
        });
    }
}
