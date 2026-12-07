package com.surya.chat.model;

import java.time.Instant;

/**
 * Represents a persisted one-on-one or group chat message.
 */
public class Message {
    private final long id;
    private final int senderId;
    private final String senderUsername;
    private final Integer receiverId;
    private final Integer groupId;
    private final String content;
    private final Instant sentAt;
    private final boolean delivered;

    public Message(
            long id,
            int senderId,
            String senderUsername,
            Integer receiverId,
            Integer groupId,
            String content,
            Instant sentAt,
            boolean delivered) {
        this.id = id;
        this.senderId = senderId;
        this.senderUsername = senderUsername;
        this.receiverId = receiverId;
        this.groupId = groupId;
        this.content = content;
        this.sentAt = sentAt;
        this.delivered = delivered;
    }

    public long getId() {
        return id;
    }

    public int getSenderId() {
        return senderId;
    }

    public String getSenderUsername() {
        return senderUsername;
    }

    public Integer getReceiverId() {
        return receiverId;
    }

    public Integer getGroupId() {
        return groupId;
    }

    public String getContent() {
        return content;
    }

    public Instant getSentAt() {
        return sentAt;
    }

    public boolean isDelivered() {
        return delivered;
    }
}
