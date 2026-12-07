package com.surya.chat.dao;

import com.surya.chat.db.Database;
import com.surya.chat.model.Group;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Data access object for {@code groups} and {@code group_members} tables.
 */
public class GroupDao {

    private final Database database;

    public GroupDao(Database database) {
        this.database = database;
    }

    public Group createGroup(String name, int createdByUserId) throws SQLException {
        String sql = "INSERT INTO chat_groups (name, created_by) VALUES (?, ?)";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, name);
            ps.setInt(2, createdByUserId);
            ps.executeUpdate();

            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    int groupId = keys.getInt(1);
                    try (PreparedStatement memberPs = conn.prepareStatement(
                            "INSERT INTO group_members (group_id, user_id, joined_at) VALUES (?, ?, ?)")) {
                        memberPs.setInt(1, groupId);
                        memberPs.setInt(2, createdByUserId);
                        memberPs.setTimestamp(3, Timestamp.from(Instant.now()));
                        memberPs.executeUpdate();
                    }
                    return new Group(groupId, name, createdByUserId);
                }
            }
        }
        throw new SQLException("Failed to retrieve generated group id for " + name);
    }

    public Optional<Group> findByName(String name) throws SQLException {
        String sql = "SELECT id, name, created_by FROM chat_groups WHERE name = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(new Group(
                            rs.getInt("id"),
                            rs.getString("name"),
                            rs.getInt("created_by")
                    ));
                }
            }
        }
        return Optional.empty();
    }

    public boolean addMember(int groupId, int userId) throws SQLException {
        if (isMember(groupId, userId)) {
            return false;
        }
        String sql = "INSERT INTO group_members (group_id, user_id, joined_at) VALUES (?, ?, ?)";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            ps.setInt(2, userId);
            ps.setTimestamp(3, Timestamp.from(Instant.now()));
            return ps.executeUpdate() > 0;
        }
    }

    public boolean removeMember(int groupId, int userId) throws SQLException {
        String sql = "DELETE FROM group_members WHERE group_id = ? AND user_id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            ps.setInt(2, userId);
            return ps.executeUpdate() > 0;
        }
    }

    public boolean isMember(int groupId, int userId) throws SQLException {
        String sql = "SELECT 1 FROM group_members WHERE group_id = ? AND user_id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            ps.setInt(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public List<String> findMemberUsernames(int groupId) throws SQLException {
        String sql = """
                SELECT u.username
                FROM group_members gm
                JOIN users u ON u.id = gm.user_id
                WHERE gm.group_id = ?
                ORDER BY u.username ASC
                """;
        List<String> usernames = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    usernames.add(rs.getString("username"));
                }
            }
        }
        return usernames;
    }

    public List<String> findGroupNamesForUser(int userId) throws SQLException {
        String sql = """
                SELECT cg.name
                FROM group_members gm
                JOIN chat_groups cg ON cg.id = gm.group_id
                WHERE gm.user_id = ?
                ORDER BY cg.name ASC
                """;
        List<String> groupNames = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    groupNames.add(rs.getString("name"));
                }
            }
        }
        return groupNames;
    }
}
