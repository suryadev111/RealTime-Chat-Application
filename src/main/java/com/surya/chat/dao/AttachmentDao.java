package com.surya.chat.dao;

import com.surya.chat.db.Database;
import com.surya.chat.model.Attachment;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Data access object for {@code attachments} metadata (no authorization or filesystem logic).
 */
public class AttachmentDao {

    public enum AttachStatus {
        OK,
        NOT_FOUND,
        FORBIDDEN,
        ALREADY_ATTACHED,
        GONE
    }

    public record MessageLink(
            long messageId,
            int senderId,
            Integer receiverId,
            Integer groupId,
            Instant messageDeletedAt
    ) {
    }

    private final Database database;

    public AttachmentDao(Database database) {
        this.database = database;
    }

    public void insert(Attachment attachment) throws SQLException {
        String sql = "INSERT INTO attachments "
                + "(id, uploader_id, original_name, stored_name, thumb_stored_name, mime_type, size_bytes, sha256, attached, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, attachment.id());
            ps.setInt(2, attachment.uploaderId());
            ps.setString(3, attachment.originalName());
            ps.setString(4, attachment.storedName());
            ps.setString(5, attachment.thumbStoredName());
            ps.setString(6, attachment.mimeType());
            ps.setLong(7, attachment.sizeBytes());
            ps.setString(8, attachment.sha256());
            ps.setBoolean(9, attachment.attached());
            ps.setTimestamp(10, Timestamp.from(attachment.createdAt() != null ? attachment.createdAt() : Instant.now()));
            ps.executeUpdate();
        }
    }

    public Optional<Attachment> findById(String id) throws SQLException {
        String sql = "SELECT id, uploader_id, original_name, stored_name, thumb_stored_name, "
                + "mime_type, size_bytes, sha256, attached, deleted_at, created_at "
                + "FROM attachments WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapRow(rs));
                }
                return Optional.empty();
            }
        }
    }

    public AttachStatus markAttached(String attachmentId, int uploaderId) throws SQLException {
        String updateSql = "UPDATE attachments SET attached = TRUE "
                + "WHERE id = ? AND uploader_id = ? AND attached = FALSE AND deleted_at IS NULL";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(updateSql)) {
            ps.setString(1, attachmentId);
            ps.setInt(2, uploaderId);
            if (ps.executeUpdate() > 0) {
                return AttachStatus.OK;
            }
        }
        Optional<Attachment> existing = findById(attachmentId);
        if (existing.isEmpty()) {
            return AttachStatus.NOT_FOUND;
        }
        Attachment att = existing.get();
        if (att.uploaderId() != uploaderId) {
            return AttachStatus.FORBIDDEN;
        }
        if (att.deletedAt() != null) {
            return AttachStatus.GONE;
        }
        return AttachStatus.ALREADY_ATTACHED;
    }

    public Optional<MessageLink> findMessageLink(String attachmentId) throws SQLException {
        String sql = "SELECT id, sender_id, receiver_id, group_id, deleted_at "
                + "FROM messages WHERE attachment_id = ? LIMIT 1";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, attachmentId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                int rcv = rs.getInt("receiver_id");
                Integer receiverId = rs.wasNull() ? null : rcv;
                int grp = rs.getInt("group_id");
                Integer groupId = rs.wasNull() ? null : grp;
                Timestamp delTs = rs.getTimestamp("deleted_at");
                return Optional.of(new MessageLink(
                        rs.getLong("id"),
                        rs.getInt("sender_id"),
                        receiverId,
                        groupId,
                        delTs != null ? delTs.toInstant() : null
                ));
            }
        }
    }

    public void softDelete(String attachmentId) throws SQLException {
        String sql = "UPDATE attachments SET deleted_at = CURRENT_TIMESTAMP, original_name = '', sha256 = '' "
                + "WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, attachmentId);
            ps.executeUpdate();
        }
    }

    public List<Attachment> findOrphansOlderThan(Instant cutoff) throws SQLException {
        String sql = "SELECT id, uploader_id, original_name, stored_name, thumb_stored_name, "
                + "mime_type, size_bytes, sha256, attached, deleted_at, created_at "
                + "FROM attachments WHERE attached = FALSE AND created_at < ?";
        List<Attachment> list = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.from(cutoff));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapRow(rs));
                }
            }
        }
        return list;
    }

    public void deleteRow(String attachmentId) throws SQLException {
        String sql = "DELETE FROM attachments WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, attachmentId);
            ps.executeUpdate();
        }
    }

    public List<Attachment> findAttachmentsInGroup(int groupId) throws SQLException {
        String sql = "SELECT a.id, a.uploader_id, a.original_name, a.stored_name, a.thumb_stored_name, "
                + "a.mime_type, a.size_bytes, a.sha256, a.attached, a.deleted_at, a.created_at "
                + "FROM attachments a "
                + "JOIN messages m ON m.attachment_id = a.id "
                + "WHERE m.group_id = ?";
        List<Attachment> list = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapRow(rs));
                }
            }
        }
        return list;
    }

    private static Attachment mapRow(ResultSet rs) throws SQLException {
        Timestamp delTs = rs.getTimestamp("deleted_at");
        Timestamp createdTs = rs.getTimestamp("created_at");
        return new Attachment(
                rs.getString("id"),
                rs.getInt("uploader_id"),
                rs.getString("original_name"),
                rs.getString("stored_name"),
                rs.getString("thumb_stored_name"),
                rs.getString("mime_type"),
                rs.getLong("size_bytes"),
                rs.getString("sha256"),
                rs.getBoolean("attached"),
                delTs != null ? delTs.toInstant() : null,
                createdTs != null ? createdTs.toInstant() : Instant.now()
        );
    }
}
