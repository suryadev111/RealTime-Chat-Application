package com.surya.chat.dao;

import com.surya.chat.db.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Data access object for {@code blocked_users}. No authorization logic lives here.
 */
public class BlockDao {

    private final Database database;

    public BlockDao(Database database) {
        this.database = database;
    }

    public void blockUser(int blockerId, int blockedId) throws SQLException {
        String sql = database.isSqlite()
                ? "INSERT OR IGNORE INTO blocked_users (blocker_id, blocked_id) VALUES (?, ?)"
                : "INSERT IGNORE INTO blocked_users (blocker_id, blocked_id) VALUES (?, ?)";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, blockerId);
            ps.setInt(2, blockedId);
            ps.executeUpdate();
        }
    }

    public void unblockUser(int blockerId, int blockedId) throws SQLException {
        String sql = "DELETE FROM blocked_users WHERE blocker_id = ? AND blocked_id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, blockerId);
            ps.setInt(2, blockedId);
            ps.executeUpdate();
        }
    }

    public boolean isBlocked(int blockerId, int blockedId) throws SQLException {
        String sql = "SELECT 1 FROM blocked_users WHERE blocker_id = ? AND blocked_id = ? LIMIT 1";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, blockerId);
            ps.setInt(2, blockedId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public boolean isBlockedEitherWay(int userA, int userB) throws SQLException {
        String sql = "SELECT 1 FROM blocked_users "
                + "WHERE (blocker_id = ? AND blocked_id = ?) OR (blocker_id = ? AND blocked_id = ?) LIMIT 1";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userA);
            ps.setInt(2, userB);
            ps.setInt(3, userB);
            ps.setInt(4, userA);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public List<String> findBlockedUsernames(int blockerId) throws SQLException {
        String sql = "SELECT u.username FROM blocked_users b "
                + "JOIN users u ON u.id = b.blocked_id "
                + "WHERE b.blocker_id = ? ORDER BY u.username";
        List<String> list = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, blockerId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(rs.getString("username"));
                }
            }
        }
        return list;
    }

    public Set<String> findBlockedEitherWayUsernames(int userId) throws SQLException {
        String sql = "SELECT u.username FROM blocked_users b "
                + "JOIN users u ON (u.id = b.blocked_id AND b.blocker_id = ?) "
                + "OR (u.id = b.blocker_id AND b.blocked_id = ?)";
        Set<String> set = new HashSet<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            ps.setInt(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    set.add(rs.getString("username"));
                }
            }
        }
        return set;
    }
}
