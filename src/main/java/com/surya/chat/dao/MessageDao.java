package com.surya.chat.dao;

import com.surya.chat.db.Database;
import com.surya.chat.model.Message;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Data access object for {@code messages} table operations.
 */
public class MessageDao {

    private final Database database;

    public MessageDao(Database database) {
        this.database = database;
    }

    public Message saveDirectMessage(int senderId, String senderUsername, int receiverId, String content, boolean delivered)
            throws SQLException {
        String sql = "INSERT INTO messages (sender_id, receiver_id, group_id, content, sent_at, delivered) VALUES (?, ?, NULL, ?, ?, ?)";
        Instant now = Instant.now();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, senderId);
            ps.setInt(2, receiverId);
            ps.setString(3, content);
            ps.setTimestamp(4, Timestamp.from(now));
            ps.setBoolean(5, delivered);
            ps.executeUpdate();

            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    long id = keys.getLong(1);
                    return new Message(id, senderId, senderUsername, receiverId, null, content, now, delivered);
                }
            }
        }
        throw new SQLException("Failed to retrieve generated message id");
    }

    public Message saveGroupMessage(int senderId, String senderUsername, int groupId, String content) throws SQLException {
        String sql = "INSERT INTO messages (sender_id, receiver_id, group_id, content, sent_at, delivered) VALUES (?, NULL, ?, ?, ?, ?)";
        Instant now = Instant.now();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, senderId);
            ps.setInt(2, groupId);
            ps.setString(3, content);
            ps.setTimestamp(4, Timestamp.from(now));
            ps.setBoolean(5, true);
            ps.executeUpdate();

            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    long id = keys.getLong(1);
                    return new Message(id, senderId, senderUsername, null, groupId, content, now, true);
                }
            }
        }
        throw new SQLException("Failed to retrieve generated group message id");
    }

    public List<Message> findUndeliveredDirectMessages(int receiverId) throws SQLException {
        String sql = """
                SELECT m.id, m.sender_id, u.username AS sender_username, m.receiver_id, m.group_id, m.content, m.sent_at, m.delivered
                FROM messages m
                JOIN users u ON u.id = m.sender_id
                WHERE m.receiver_id = ? AND m.delivered = FALSE
                ORDER BY m.sent_at ASC, m.id ASC
                """;
        List<Message> results = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, receiverId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    results.add(mapRow(rs));
                }
            }
        }
        return results;
    }

    public void markDelivered(long messageId) throws SQLException {
        String sql = "UPDATE messages SET delivered = TRUE WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, messageId);
            ps.executeUpdate();
        }
    }

    public void markAllDirectDelivered(List<Long> messageIds) throws SQLException {
        if (messageIds == null || messageIds.isEmpty()) {
            return;
        }
        String sql = "UPDATE messages SET delivered = TRUE WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            for (Long id : messageIds) {
                ps.setLong(1, id);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    public List<Message> findDirectHistory(int userAId, int userBId, int limit) throws SQLException {
        String sql = """
                SELECT m.id, m.sender_id, u.username AS sender_username, m.receiver_id, m.group_id, m.content, m.sent_at, m.delivered
                FROM messages m
                JOIN users u ON u.id = m.sender_id
                WHERE m.group_id IS NULL
                  AND ((m.sender_id = ? AND m.receiver_id = ?) OR (m.sender_id = ? AND m.receiver_id = ?))
                ORDER BY m.sent_at DESC, m.id DESC
                LIMIT ?
                """;
        List<Message> results = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userAId);
            ps.setInt(2, userBId);
            ps.setInt(3, userBId);
            ps.setInt(4, userAId);
            ps.setInt(5, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    results.add(mapRow(rs));
                }
            }
        }
        Collections.reverse(results);
        return results;
    }

    public List<Message> findGroupHistory(int groupId, int userId, int limit) throws SQLException {
        String sql = """
                SELECT m.id, m.sender_id, u.username AS sender_username, m.receiver_id, m.group_id, m.content, m.sent_at, m.delivered
                FROM messages m
                JOIN users u ON u.id = m.sender_id
                JOIN group_members gm ON gm.group_id = m.group_id AND gm.user_id = ?
                WHERE m.group_id = ? AND m.sent_at >= gm.joined_at
                ORDER BY m.sent_at DESC, m.id DESC
                LIMIT ?
                """;
        List<Message> results = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            ps.setInt(2, groupId);
            ps.setInt(3, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    results.add(mapRow(rs));
                }
            }
        }
        Collections.reverse(results);
        return results;
    }

    private Message mapRow(ResultSet rs) throws SQLException {
        int receiverVal = rs.getInt("receiver_id");
        Integer receiverId = rs.wasNull() ? null : receiverVal;
        int groupVal = rs.getInt("group_id");
        Integer groupId = rs.wasNull() ? null : groupVal;
        Timestamp ts = rs.getTimestamp("sent_at");
        Instant sentAt = ts != null ? ts.toInstant() : Instant.now();

        return new Message(
                rs.getLong("id"),
                rs.getInt("sender_id"),
                rs.getString("sender_username"),
                receiverId,
                groupId,
                rs.getString("content"),
                sentAt,
                rs.getBoolean("delivered")
        );
    }
}
