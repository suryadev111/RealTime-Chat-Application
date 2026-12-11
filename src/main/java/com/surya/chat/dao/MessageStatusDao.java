package com.surya.chat.dao;

import com.surya.chat.db.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Data access object for {@code message_status} delivery and read receipts.
 */
public class MessageStatusDao {

    public record GroupCounts(int deliveredCount, int readCount, int memberCount) {
    }

    private final Database database;

    public MessageStatusDao(Database database) {
        this.database = database;
    }

    /**
     * Inserts DELIVERED if no status row exists yet; never downgrades READ.
     *
     * @return {@code true} if a new DELIVERED row was inserted.
     */
    public boolean upsertDelivered(long messageId, int userId) throws SQLException {
        String selectSql = "SELECT status FROM message_status WHERE message_id = ? AND user_id = ?";
        String insertSql = "INSERT INTO message_status (message_id, user_id, status, updated_at) VALUES (?, ?, 'DELIVERED', ?)";
        try (Connection conn = database.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement(selectSql)) {
                ps.setLong(1, messageId);
                ps.setInt(2, userId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return false;
                    }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                ps.setLong(1, messageId);
                ps.setInt(2, userId);
                ps.setTimestamp(3, Timestamp.from(Instant.now()));
                ps.executeUpdate();
                return true;
            } catch (SQLException e) {
                if (MessageDao.isUniqueConstraintViolation(e)) {
                    return false;
                }
                throw e;
            }
        }
    }

    /**
     * Inserts or upgrades status to READ.
     *
     * @return {@code true} if status changed to READ.
     */
    public boolean upsertRead(long messageId, int userId) throws SQLException {
        String selectSql = "SELECT status FROM message_status WHERE message_id = ? AND user_id = ?";
        String insertSql = "INSERT INTO message_status (message_id, user_id, status, updated_at) VALUES (?, ?, 'READ', ?)";
        String updateSql = "UPDATE message_status SET status = 'READ', updated_at = ? WHERE message_id = ? AND user_id = ?";
        Instant now = Instant.now();
        try (Connection conn = database.getConnection()) {
            String existing = null;
            try (PreparedStatement ps = conn.prepareStatement(selectSql)) {
                ps.setLong(1, messageId);
                ps.setInt(2, userId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        existing = rs.getString("status");
                    }
                }
            }
            if ("READ".equals(existing)) {
                return false;
            }
            if (existing == null) {
                try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                    ps.setLong(1, messageId);
                    ps.setInt(2, userId);
                    ps.setTimestamp(3, Timestamp.from(now));
                    ps.executeUpdate();
                    return true;
                } catch (SQLException e) {
                    if (!MessageDao.isUniqueConstraintViolation(e)) {
                        throw e;
                    }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(updateSql)) {
                ps.setTimestamp(1, Timestamp.from(now));
                ps.setLong(2, messageId);
                ps.setInt(3, userId);
                return ps.executeUpdate() > 0;
            }
        }
    }

    public Map<Long, String> findDirectStatuses(List<Long> messageIds, int recipientId) throws SQLException {
        Map<Long, String> result = new HashMap<>();
        if (messageIds == null || messageIds.isEmpty()) {
            return result;
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(messageIds.size(), "?"));
        String sql = "SELECT message_id, status FROM message_status WHERE user_id = ? AND message_id IN (" + placeholders + ")";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, recipientId);
            for (int i = 0; i < messageIds.size(); i++) {
                ps.setLong(2 + i, messageIds.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String status = rs.getString("status");
                    result.put(rs.getLong("message_id"), "READ".equals(status) ? "read" : "delivered");
                }
            }
        }
        return result;
    }

    public GroupCounts findGroupCounts(long messageId, int groupId, int senderId) throws SQLException {
        String memberCountSql = "SELECT COUNT(*) FROM group_members WHERE group_id = ? AND user_id <> ?";
        String statusSql = """
                SELECT
                    SUM(CASE WHEN ms.status IN ('DELIVERED', 'READ') THEN 1 ELSE 0 END) AS delivered_cnt,
                    SUM(CASE WHEN ms.status = 'READ' THEN 1 ELSE 0 END) AS read_cnt
                FROM message_status ms
                JOIN group_members gm ON gm.user_id = ms.user_id AND gm.group_id = ?
                WHERE ms.message_id = ? AND ms.user_id <> ?
                """;
        try (Connection conn = database.getConnection()) {
            int memberCount = 0;
            try (PreparedStatement ps = conn.prepareStatement(memberCountSql)) {
                ps.setInt(1, groupId);
                ps.setInt(2, senderId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        memberCount = rs.getInt(1);
                    }
                }
            }
            int deliveredCount = 0;
            int readCount = 0;
            try (PreparedStatement ps = conn.prepareStatement(statusSql)) {
                ps.setInt(1, groupId);
                ps.setLong(2, messageId);
                ps.setInt(3, senderId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        deliveredCount = rs.getInt("delivered_cnt");
                        readCount = rs.getInt("read_cnt");
                    }
                }
            }
            return new GroupCounts(deliveredCount, readCount, memberCount);
        }
    }
}
