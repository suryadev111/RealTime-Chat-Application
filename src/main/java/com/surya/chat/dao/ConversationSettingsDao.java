package com.surya.chat.dao;

import com.surya.chat.db.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Single source of truth for per-user, per-conversation mute and archive settings.
 */
public class ConversationSettingsDao {

    public record ConversationSetting(String conversation, boolean muted, boolean archived) {
    }

    private final Database database;

    public ConversationSettingsDao(Database database) {
        this.database = database;
    }

    public ConversationSetting upsert(int userId, String conversation, Boolean muted, Boolean archived)
            throws SQLException {
        Optional<ConversationSetting> existing = find(userId, conversation);
        boolean nextMuted = muted != null ? muted : existing.map(ConversationSetting::muted).orElse(false);
        boolean nextArchived = archived != null ? archived : existing.map(ConversationSetting::archived).orElse(false);

        String sql = database.isSqlite()
                ? "INSERT INTO conversation_settings (user_id, conversation, muted, archived) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT(user_id, conversation) DO UPDATE SET muted = excluded.muted, archived = excluded.archived, updated_at = CURRENT_TIMESTAMP"
                : "INSERT INTO conversation_settings (user_id, conversation, muted, archived) VALUES (?, ?, ?, ?) "
                + "ON DUPLICATE KEY UPDATE muted = VALUES(muted), archived = VALUES(archived), updated_at = CURRENT_TIMESTAMP";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            ps.setString(2, conversation);
            ps.setBoolean(3, nextMuted);
            ps.setBoolean(4, nextArchived);
            ps.executeUpdate();
        }
        return new ConversationSetting(conversation, nextMuted, nextArchived);
    }

    public Optional<ConversationSetting> find(int userId, String conversation) throws SQLException {
        String sql = "SELECT conversation, muted, archived FROM conversation_settings "
                + "WHERE user_id = ? AND conversation = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            ps.setString(2, conversation);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(new ConversationSetting(
                            rs.getString("conversation"),
                            rs.getBoolean("muted"),
                            rs.getBoolean("archived")
                    ));
                }
                return Optional.empty();
            }
        }
    }

    public List<ConversationSetting> findAllForUser(int userId) throws SQLException {
        String sql = "SELECT conversation, muted, archived FROM conversation_settings WHERE user_id = ?";
        List<ConversationSetting> list = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new ConversationSetting(
                            rs.getString("conversation"),
                            rs.getBoolean("muted"),
                            rs.getBoolean("archived")
                    ));
                }
            }
        }
        return list;
    }

    public void unarchiveIfArchived(int userId, String conversation) throws SQLException {
        String sql = "UPDATE conversation_settings SET archived = FALSE, updated_at = CURRENT_TIMESTAMP "
                + "WHERE user_id = ? AND conversation = ? AND archived = TRUE";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            ps.setString(2, conversation);
            ps.executeUpdate();
        }
    }

    public void renameGroupConversation(String oldName, String newName) throws SQLException {
        String sql = "UPDATE conversation_settings SET conversation = ? WHERE conversation = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, "group:" + newName);
            ps.setString(2, "group:" + oldName);
            ps.executeUpdate();
        }
    }
}
