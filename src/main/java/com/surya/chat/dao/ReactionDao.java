package com.surya.chat.dao;

import com.surya.chat.db.Database;
import com.surya.chat.model.Message;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Data access object for {@code reactions} table operations.
 */
public class ReactionDao {

    private final Database database;

    public ReactionDao(Database database) {
        this.database = database;
    }

    /**
     * Adds a reaction if not already present.
     *
     * @return {@code true} if newly added, {@code false} if already present.
     */
    public boolean addReaction(long messageId, int userId, String emoji) throws SQLException {
        String checkSql = "SELECT 1 FROM reactions WHERE message_id = ? AND user_id = ? AND emoji = ?";
        String insertSql = "INSERT INTO reactions (message_id, user_id, emoji) VALUES (?, ?, ?)";
        try (Connection conn = database.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement(checkSql)) {
                ps.setLong(1, messageId);
                ps.setInt(2, userId);
                ps.setString(3, emoji);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return false;
                    }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                ps.setLong(1, messageId);
                ps.setInt(2, userId);
                ps.setString(3, emoji);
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
     * Removes a reaction if present.
     *
     * @return {@code true} if removed, {@code false} if absent.
     */
    public boolean removeReaction(long messageId, int userId, String emoji) throws SQLException {
        String sql = "DELETE FROM reactions WHERE message_id = ? AND user_id = ? AND emoji = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, messageId);
            ps.setInt(2, userId);
            ps.setString(3, emoji);
            return ps.executeUpdate() > 0;
        }
    }

    public void deleteAllForMessage(long messageId) throws SQLException {
        String sql = "DELETE FROM reactions WHERE message_id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, messageId);
            ps.executeUpdate();
        }
    }

    public Map<Long, List<Message.ReactionSummary>> findReactionsForMessages(List<Long> messageIds, int viewerUserId)
            throws SQLException {
        Map<Long, List<Message.ReactionSummary>> result = new HashMap<>();
        if (messageIds == null || messageIds.isEmpty()) {
            return result;
        }
        String placeholders = String.join(",", Collections.nCopies(messageIds.size(), "?"));
        String sql = """
                SELECT r.message_id, r.emoji, r.user_id, u.username
                FROM reactions r
                JOIN users u ON u.id = r.user_id
                WHERE r.message_id IN (%s)
                ORDER BY r.created_at ASC, r.user_id ASC
                """.formatted(placeholders);

        Map<Long, Map<String, ReactionAccumulator>> grouped = new HashMap<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < messageIds.size(); i++) {
                ps.setLong(1 + i, messageIds.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long msgId = rs.getLong("message_id");
                    String emoji = rs.getString("emoji");
                    int userId = rs.getInt("user_id");
                    String username = rs.getString("username");
                    grouped.computeIfAbsent(msgId, k -> new LinkedHashMap<>())
                            .computeIfAbsent(emoji, k -> new ReactionAccumulator())
                            .add(userId, username, viewerUserId);
                }
            }
        }

        for (Map.Entry<Long, Map<String, ReactionAccumulator>> entry : grouped.entrySet()) {
            List<Message.ReactionSummary> list = new ArrayList<>(entry.getValue().size());
            for (Map.Entry<String, ReactionAccumulator> emojiEntry : entry.getValue().entrySet()) {
                ReactionAccumulator acc = emojiEntry.getValue();
                list.add(new Message.ReactionSummary(emojiEntry.getKey(), acc.count, acc.mine, List.copyOf(acc.users)));
            }
            result.put(entry.getKey(), List.copyOf(list));
        }
        return result;
    }

    private static final class ReactionAccumulator {
        int count;
        boolean mine;
        final List<String> users = new ArrayList<>(5);

        void add(int userId, String username, int viewerUserId) {
            count++;
            if (userId == viewerUserId) {
                mine = true;
            }
            if (users.size() < 5) {
                users.add(username);
            }
        }
    }
}
