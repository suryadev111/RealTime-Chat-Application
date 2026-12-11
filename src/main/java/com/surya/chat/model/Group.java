package com.surya.chat.model;

import java.time.Instant;

/**
 * Represents a chat group and its metadata/member/pin views.
 */
public class Group {

    public record GroupSummary(int id, String name, String description, String role, boolean muted) {
    }

    public record MemberInfo(String user, String role, boolean online) {
    }

    public record PinnedMessageInfo(long messageId, String sender, String preview, String pinnedBy, Instant pinnedAt) {
    }

    private final int id;
    private final String name;
    private final int createdBy;
    private final String description;
    private final String inviteCode;

    public Group(int id, String name, int createdBy) {
        this(id, name, createdBy, null, null);
    }

    public Group(int id, String name, int createdBy, String description, String inviteCode) {
        this.id = id;
        this.name = name;
        this.createdBy = createdBy;
        this.description = description;
        this.inviteCode = inviteCode;
    }

    public int getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public int getCreatedBy() {
        return createdBy;
    }

    public String getDescription() {
        return description;
    }

    public String getInviteCode() {
        return inviteCode;
    }
}
