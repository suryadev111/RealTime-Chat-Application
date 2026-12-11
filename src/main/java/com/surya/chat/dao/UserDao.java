package com.surya.chat.dao;

import com.surya.chat.db.Database;
import com.surya.chat.model.User;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Data access object for {@code users} table operations.
 */
public class UserDao {

    private static final String USER_COLS =
            "id, username, password_hash, created_at, display_name, bio, avatar_attachment_id, "
                    + "last_seen_at, sound_enabled, desktop_notifications, notify_only_mentions_or_dms, "
                    + "unarchive_on_message, status";

    private final Database database;

    public UserDao(Database database) {
        this.database = database;
    }

    public User create(String username, String passwordHash) throws SQLException {
        String sql = "INSERT INTO users (username, password_hash) VALUES (?, ?)";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, username);
            ps.setString(2, passwordHash);
            ps.executeUpdate();

            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    int id = keys.getInt(1);
                    return new User(id, username, passwordHash, Instant.now());
                }
            }
        }
        throw new SQLException("Failed to retrieve generated user id for " + username);
    }

    public Optional<User> findByUsername(String username) throws SQLException {
        String sql = "SELECT " + USER_COLS + " FROM users WHERE username = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapRow(rs));
                }
            }
        }
        return Optional.empty();
    }

    public Optional<User> findById(int id) throws SQLException {
        String sql = "SELECT " + USER_COLS + " FROM users WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapRow(rs));
                }
            }
        }
        return Optional.empty();
    }

    public java.util.List<String> findAllUsernamesExcept(int excludedUserId) throws SQLException {
        String sql = "SELECT username FROM users WHERE id <> ? ORDER BY username ASC";
        java.util.List<String> usernames = new java.util.ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, excludedUserId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    usernames.add(rs.getString("username"));
                }
            }
        }
        return usernames;
    }

    public boolean isSendReadReceipts(int userId) throws SQLException {
        String sql = "SELECT send_read_receipts FROM users WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getBoolean("send_read_receipts");
                }
            }
        }
        return true;
    }

    public void updateSendReadReceipts(int userId, boolean enabled) throws SQLException {
        String sql = "UPDATE users SET send_read_receipts = ? WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setBoolean(1, enabled);
            ps.setInt(2, userId);
            ps.executeUpdate();
        }
    }

    public void updateLastSeen(int userId, Instant lastSeenAt) throws SQLException {
        String sql = "UPDATE users SET last_seen_at = ? WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.from(lastSeenAt != null ? lastSeenAt : Instant.now()));
            ps.setInt(2, userId);
            ps.executeUpdate();
        }
    }

    public void updatePasswordHash(int userId, String newHash) throws SQLException {
        String sql = "UPDATE users SET password_hash = ? WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, newHash);
            ps.setInt(2, userId);
            ps.executeUpdate();
        }
    }

    public void updateProfile(int userId, String displayName, String bio, String avatarAttachmentId) throws SQLException {
        String sql = "UPDATE users SET display_name = ?, bio = ?, avatar_attachment_id = ? WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            if (displayName != null) ps.setString(1, displayName); else ps.setNull(1, Types.VARCHAR);
            if (bio != null) ps.setString(2, bio); else ps.setNull(2, Types.VARCHAR);
            if (avatarAttachmentId != null) ps.setString(3, avatarAttachmentId); else ps.setNull(3, Types.CHAR);
            ps.setInt(4, userId);
            ps.executeUpdate();
        }
    }

    public void updatePreferences(
            int userId,
            boolean soundEnabled,
            boolean desktopNotifications,
            boolean notifyOnlyMentionsOrDMs,
            boolean unarchiveOnMessage) throws SQLException {
        String sql = "UPDATE users SET sound_enabled = ?, desktop_notifications = ?, "
                + "notify_only_mentions_or_dms = ?, unarchive_on_message = ? WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setBoolean(1, soundEnabled);
            ps.setBoolean(2, desktopNotifications);
            ps.setBoolean(3, notifyOnlyMentionsOrDMs);
            ps.setBoolean(4, unarchiveOnMessage);
            ps.setInt(5, userId);
            ps.executeUpdate();
        }
    }

    public List<User> searchUsers(int callerId, String query, int limit) throws SQLException {
        String escaped = escapeLike(query.toLowerCase(Locale.ROOT));
        String prefix = escaped + "%";
        String sub = "%" + escaped + "%";
        String sql = "SELECT " + USER_COLS + " FROM users u "
                + "WHERE u.id <> ? AND u.status = 'ACTIVE' "
                + "AND NOT EXISTS (SELECT 1 FROM blocked_users b WHERE b.blocker_id = u.id AND b.blocked_id = ?) "
                + "AND (LOWER(u.username) LIKE ? ESCAPE '!' OR LOWER(COALESCE(u.display_name, '')) LIKE ? ESCAPE '!') "
                + "ORDER BY CASE WHEN LOWER(u.username) LIKE ? ESCAPE '!' THEN 0 "
                + "WHEN LOWER(COALESCE(u.display_name, '')) LIKE ? ESCAPE '!' THEN 1 ELSE 2 END, u.username ASC "
                + "LIMIT ?";
        List<User> list = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, callerId);
            ps.setInt(2, callerId);
            ps.setString(3, sub);
            ps.setString(4, sub);
            ps.setString(5, prefix);
            ps.setString(6, prefix);
            ps.setInt(7, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapRow(rs));
                }
            }
        }
        return list;
    }

    private static String escapeLike(String s) {
        return s.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private User mapRow(ResultSet rs) throws SQLException {
        Timestamp ts = rs.getTimestamp("created_at");
        Instant createdAt = ts != null ? ts.toInstant() : Instant.now();
        Timestamp lsTs = rs.getTimestamp("last_seen_at");
        Instant lastSeenAt = lsTs != null ? lsTs.toInstant() : null;
        return new User(
                rs.getInt("id"),
                rs.getString("username"),
                rs.getString("password_hash"),
                createdAt,
                rs.getString("display_name"),
                rs.getString("bio"),
                rs.getString("avatar_attachment_id"),
                lastSeenAt,
                rs.getBoolean("sound_enabled"),
                rs.getBoolean("desktop_notifications"),
                rs.getBoolean("notify_only_mentions_or_dms"),
                rs.getBoolean("unarchive_on_message"),
                rs.getString("status")
        );
    }
}
