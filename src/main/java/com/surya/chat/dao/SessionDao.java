package com.surya.chat.dao;

import com.surya.chat.db.Database;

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
 * JDBC data access for persistent hashed session tokens.
 */
public class SessionDao {

    public record SessionRecord(
            String tokenHash,
            int userId,
            Instant createdAt,
            Instant expiresAt,
            Instant lastSeenAt,
            String deviceLabel
    ) {
    }

    private final Database database;

    public SessionDao(Database database) {
        this.database = database;
    }

    public void insert(String tokenHash, int userId, Instant createdAt, Instant expiresAt, String deviceLabel)
            throws SQLException {
        String sql = "INSERT INTO sessions (token_hash, user_id, created_at, expires_at, last_seen_at, device_label) VALUES (?, ?, ?, ?, ?, ?)";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, tokenHash);
            ps.setInt(2, userId);
            ps.setTimestamp(3, Timestamp.from(createdAt));
            ps.setTimestamp(4, Timestamp.from(expiresAt));
            ps.setTimestamp(5, Timestamp.from(createdAt));
            ps.setString(6, deviceLabel);
            ps.executeUpdate();
        }
    }

    public Optional<SessionRecord> findByTokenHash(String tokenHash) throws SQLException {
        String sql = "SELECT token_hash, user_id, created_at, expires_at, last_seen_at, device_label FROM sessions WHERE token_hash = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, tokenHash);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(new SessionRecord(
                            rs.getString("token_hash"),
                            rs.getInt("user_id"),
                            rs.getTimestamp("created_at").toInstant(),
                            rs.getTimestamp("expires_at").toInstant(),
                            rs.getTimestamp("last_seen_at").toInstant(),
                            rs.getString("device_label")
                    ));
                }
                return Optional.empty();
            }
        }
    }

    public void updateExpiryAndLastSeen(String tokenHash, Instant expiresAt, Instant lastSeenAt) throws SQLException {
        String sql = "UPDATE sessions SET expires_at = ?, last_seen_at = ? WHERE token_hash = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.from(expiresAt));
            ps.setTimestamp(2, Timestamp.from(lastSeenAt));
            ps.setString(3, tokenHash);
            ps.executeUpdate();
        }
    }

    public void deleteByTokenHash(String tokenHash) throws SQLException {
        String sql = "DELETE FROM sessions WHERE token_hash = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, tokenHash);
            ps.executeUpdate();
        }
    }

    public int deleteAllForUserExcept(int userId, String keepTokenHash) throws SQLException {
        String sql = (keepTokenHash != null && !keepTokenHash.isBlank())
                ? "DELETE FROM sessions WHERE user_id = ? AND token_hash <> ?"
                : "DELETE FROM sessions WHERE user_id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            if (keepTokenHash != null && !keepTokenHash.isBlank()) {
                ps.setString(2, keepTokenHash);
            }
            return ps.executeUpdate();
        }
    }

    public List<SessionRecord> findByUserId(int userId) throws SQLException {
        String sql = "SELECT token_hash, user_id, created_at, expires_at, last_seen_at, device_label "
                + "FROM sessions WHERE user_id = ? ORDER BY last_seen_at DESC";
        List<SessionRecord> list = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new SessionRecord(
                            rs.getString("token_hash"),
                            rs.getInt("user_id"),
                            rs.getTimestamp("created_at").toInstant(),
                            rs.getTimestamp("expires_at").toInstant(),
                            rs.getTimestamp("last_seen_at").toInstant(),
                            rs.getString("device_label")
                    ));
                }
            }
        }
        return list;
    }

    public int enforceUserSessionCap(int userId, int maxPerUser) throws SQLException {
        if (maxPerUser <= 0) {
            return 0;
        }
        String selectSql = "SELECT token_hash FROM sessions WHERE user_id = ? ORDER BY last_seen_at ASC, created_at ASC";
        List<String> hashes = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(selectSql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    hashes.add(rs.getString("token_hash"));
                }
            }
        }
        int toDelete = hashes.size() - maxPerUser;
        if (toDelete <= 0) {
            return 0;
        }
        String delSql = "DELETE FROM sessions WHERE token_hash = ?";
        int deleted = 0;
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(delSql)) {
            for (int i = 0; i < toDelete; i++) {
                ps.setString(1, hashes.get(i));
                deleted += ps.executeUpdate();
            }
        }
        return deleted;
    }

    public int deleteExpired(Instant now) throws SQLException {
        String sql = "DELETE FROM sessions WHERE expires_at < ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.from(now));
            return ps.executeUpdate();
        }
    }
}
