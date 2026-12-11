package com.surya.chat.model;

import java.time.Instant;

/**
 * Represents a registered user account along with profile and preference fields.
 */
public class User {
    private final int id;
    private final String username;
    private final String passwordHash;
    private final Instant createdAt;
    private final String displayName;
    private final String bio;
    private final String avatarAttachmentId;
    private final Instant lastSeenAt;
    private final boolean soundEnabled;
    private final boolean desktopNotifications;
    private final boolean notifyOnlyMentionsOrDMs;
    private final boolean unarchiveOnMessage;
    private final String status;

    public User(int id, String username, String passwordHash, Instant createdAt) {
        this(id, username, passwordHash, createdAt, null, null, null, null,
                true, true, false, false, "ACTIVE");
    }

    public User(
            int id,
            String username,
            String passwordHash,
            Instant createdAt,
            String displayName,
            String bio,
            String avatarAttachmentId,
            Instant lastSeenAt,
            boolean soundEnabled,
            boolean desktopNotifications,
            boolean notifyOnlyMentionsOrDMs,
            boolean unarchiveOnMessage,
            String status) {
        this.id = id;
        this.username = username;
        this.passwordHash = passwordHash;
        this.createdAt = createdAt;
        this.displayName = displayName;
        this.bio = bio;
        this.avatarAttachmentId = avatarAttachmentId;
        this.lastSeenAt = lastSeenAt;
        this.soundEnabled = soundEnabled;
        this.desktopNotifications = desktopNotifications;
        this.notifyOnlyMentionsOrDMs = notifyOnlyMentionsOrDMs;
        this.unarchiveOnMessage = unarchiveOnMessage;
        this.status = status != null ? status : "ACTIVE";
    }

    public int getId() { return id; }
    public String getUsername() { return username; }
    public String getPasswordHash() { return passwordHash; }
    public Instant getCreatedAt() { return createdAt; }
    public String getDisplayName() { return displayName; }
    public String getBio() { return bio; }
    public String getAvatarAttachmentId() { return avatarAttachmentId; }
    public Instant getLastSeenAt() { return lastSeenAt; }
    public boolean isSoundEnabled() { return soundEnabled; }
    public boolean isDesktopNotifications() { return desktopNotifications; }
    public boolean isNotifyOnlyMentionsOrDMs() { return notifyOnlyMentionsOrDMs; }
    public boolean isUnarchiveOnMessage() { return unarchiveOnMessage; }
    public String getStatus() { return status; }

    public record SearchResult(String username, String displayName, boolean hasAvatar, boolean online, Instant lastSeenAt) {
    }

    public record ProfileView(String username, String displayName, String bio, String avatarAttachmentId, boolean online, Instant lastSeenAt) {
    }

    public record PreferencesView(
            boolean soundEnabled,
            boolean desktopNotifications,
            boolean notifyOnlyMentionsOrDMs,
            boolean unarchiveOnMessage) {
    }
}
