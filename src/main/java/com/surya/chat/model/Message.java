package com.surya.chat.model;

import java.time.Instant;
import java.util.List;

/**
 * Represents a persisted one-on-one or group chat message.
 */
public class Message {

    public record ReplyInfo(long messageId, String from, String preview, boolean deleted) {
        public static String truncatePreview(String content) {
            if (content == null) {
                return null;
            }
            return content.length() <= 100 ? content : content.substring(0, 100);
        }
    }

    public record ReactionSummary(String emoji, int count, boolean mine, List<String> users) {
    }

    private final long id;
    private final int senderId;
    private final String senderUsername;
    private final Integer receiverId;
    private final Integer groupId;
    private final String content;
    private final Instant sentAt;
    private final boolean delivered;
    private final String clientMsgId;
    private final ReplyInfo replyTo;
    private final Instant editedAt;
    private final Instant deletedAt;
    private String status;
    private Integer deliveredCount;
    private Integer readCount;
    private Integer memberCount;
    private List<ReactionSummary> reactions = List.of();
    private String attachmentId;
    private Attachment.Summary attachment;

    public Message(
            long id,
            int senderId,
            String senderUsername,
            Integer receiverId,
            Integer groupId,
            String content,
            Instant sentAt,
            boolean delivered) {
        this(id, senderId, senderUsername, receiverId, groupId, content, sentAt, delivered, null, null, null, null);
    }

    public Message(
            long id,
            int senderId,
            String senderUsername,
            Integer receiverId,
            Integer groupId,
            String content,
            Instant sentAt,
            boolean delivered,
            String clientMsgId) {
        this(id, senderId, senderUsername, receiverId, groupId, content, sentAt, delivered, clientMsgId, null, null, null);
    }

    public Message(
            long id,
            int senderId,
            String senderUsername,
            Integer receiverId,
            Integer groupId,
            String content,
            Instant sentAt,
            boolean delivered,
            String clientMsgId,
            ReplyInfo replyTo,
            Instant editedAt,
            Instant deletedAt) {
        this.id = id;
        this.senderId = senderId;
        this.senderUsername = senderUsername;
        this.receiverId = receiverId;
        this.groupId = groupId;
        this.content = content;
        this.sentAt = sentAt;
        this.delivered = delivered;
        this.clientMsgId = clientMsgId;
        this.replyTo = replyTo;
        this.editedAt = editedAt;
        this.deletedAt = deletedAt;
    }

    public long getId() { return id; }
    public int getSenderId() { return senderId; }
    public String getSenderUsername() { return senderUsername; }
    public Integer getReceiverId() { return receiverId; }
    public Integer getGroupId() { return groupId; }
    public String getContent() { return content; }
    public Instant getSentAt() { return sentAt; }
    public boolean isDelivered() { return delivered; }
    public String getClientMsgId() { return clientMsgId; }
    public ReplyInfo getReplyTo() { return replyTo; }
    public Instant getEditedAt() { return editedAt; }
    public Instant getDeletedAt() { return deletedAt; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Integer getDeliveredCount() { return deliveredCount; }
    public void setDeliveredCount(Integer deliveredCount) { this.deliveredCount = deliveredCount; }
    public Integer getReadCount() { return readCount; }
    public void setReadCount(Integer readCount) { this.readCount = readCount; }
    public Integer getMemberCount() { return memberCount; }
    public void setMemberCount(Integer memberCount) { this.memberCount = memberCount; }
    public List<ReactionSummary> getReactions() { return reactions; }
    public void setReactions(List<ReactionSummary> reactions) {
        this.reactions = reactions != null ? List.copyOf(reactions) : List.of();
    }
    public boolean isEdited() { return editedAt != null; }
    public boolean isDeleted() { return deletedAt != null; }
    public String getAttachmentId() { return attachmentId; }
    public void setAttachmentId(String attachmentId) { this.attachmentId = attachmentId; }
    public Attachment.Summary getAttachment() { return attachment; }
    public void setAttachment(Attachment.Summary attachment) { this.attachment = attachment; }
}
