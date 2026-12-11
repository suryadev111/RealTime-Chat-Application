package com.surya.chat.dao;

import com.surya.chat.db.Database;
import com.surya.chat.model.Group;
import com.surya.chat.model.Message;

import java.security.SecureRandom;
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
 * Data access object for {@code chat_groups}, {@code group_members}, and {@code pinned_messages} tables.
 */
public class GroupDao {

    public static final String ROLE_ADMIN = "ADMIN";
    public static final String ROLE_MEMBER = "MEMBER";

    private static final String INVITE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int INVITE_LENGTH = 12;
    private static final SecureRandom RANDOM = new SecureRandom();

    public record MemberRow(String username, String role) {
    }

    public enum LeaveOrRemoveResult {
        REMOVED, GROUP_DELETED, NOT_A_MEMBER, LAST_ADMIN
    }

    public enum RoleChangeResult {
        UPDATED, NO_CHANGE, NOT_A_MEMBER, LAST_ADMIN
    }

    private final Database database;

    public GroupDao(Database database) {
        this.database = database;
    }

    public static String generateInviteCode() {
        StringBuilder sb = new StringBuilder(INVITE_LENGTH);
        for (int i = 0; i < INVITE_LENGTH; i++) {
            sb.append(INVITE_ALPHABET.charAt(RANDOM.nextInt(INVITE_ALPHABET.length())));
        }
        return sb.toString();
    }

    public Group createGroup(String name, int createdByUserId) throws SQLException {
        String inviteCode = generateInviteCode();
        String sql = "INSERT INTO chat_groups (name, created_by, invite_code) VALUES (?, ?, ?)";
        try (Connection conn = database.getConnection()) {
            boolean prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, name);
                ps.setInt(2, createdByUserId);
                ps.setString(3, inviteCode);
                ps.executeUpdate();

                try (ResultSet keys = ps.getGeneratedKeys()) {
                    if (keys.next()) {
                        int groupId = keys.getInt(1);
                        try (PreparedStatement memberPs = conn.prepareStatement(
                                "INSERT INTO group_members (group_id, user_id, joined_at, role, muted) VALUES (?, ?, ?, ?, ?)")) {
                            memberPs.setInt(1, groupId);
                            memberPs.setInt(2, createdByUserId);
                            memberPs.setTimestamp(3, Timestamp.from(Instant.now()));
                            memberPs.setString(4, ROLE_ADMIN);
                            memberPs.setBoolean(5, false);
                            memberPs.executeUpdate();
                        }
                        conn.commit();
                        return new Group(groupId, name, createdByUserId, null, inviteCode);
                    }
                }
                conn.rollback();
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(prevAuto);
            }
        }
        throw new SQLException("Failed to retrieve generated group id for " + name);
    }

    public Optional<Group> findByName(String name) throws SQLException {
        String sql = "SELECT id, name, created_by, description, invite_code FROM chat_groups WHERE name = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapGroup(rs));
                }
            }
        }
        return Optional.empty();
    }

    public Optional<Group> findById(int groupId) throws SQLException {
        String sql = "SELECT id, name, created_by, description, invite_code FROM chat_groups WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapGroup(rs));
                }
            }
        }
        return Optional.empty();
    }

    public Optional<Group> findByInviteCode(String code) throws SQLException {
        String sql = "SELECT id, name, created_by, description, invite_code FROM chat_groups WHERE invite_code = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, code);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapGroup(rs));
                }
            }
        }
        return Optional.empty();
    }

    private static Group mapGroup(ResultSet rs) throws SQLException {
        return new Group(
                rs.getInt("id"),
                rs.getString("name"),
                rs.getInt("created_by"),
                rs.getString("description"),
                rs.getString("invite_code")
        );
    }

    public boolean addMember(int groupId, int userId) throws SQLException {
        String sql = "INSERT INTO group_members (group_id, user_id, joined_at, role, muted) VALUES (?, ?, ?, ?, ?)";
        try (Connection conn = database.getConnection()) {
            boolean prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                if (isMember(conn, groupId, userId)) {
                    conn.rollback();
                    return false;
                }
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setInt(1, groupId);
                    ps.setInt(2, userId);
                    ps.setTimestamp(3, Timestamp.from(Instant.now()));
                    ps.setString(4, ROLE_MEMBER);
                    ps.setBoolean(5, false);
                    boolean added = ps.executeUpdate() > 0;
                    conn.commit();
                    return added;
                }
            } catch (SQLException e) {
                conn.rollback();
                if (MessageDao.isUniqueConstraintViolation(e)) {
                    return false;
                }
                throw e;
            } finally {
                conn.setAutoCommit(prevAuto);
            }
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

    public LeaveOrRemoveResult removeMemberTransactional(int groupId, int userId, boolean deleteGroupIfLastMember)
            throws SQLException {
        try (Connection conn = database.getConnection()) {
            boolean prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                String role = getRole(conn, groupId, userId).orElse(null);
                if (role == null) {
                    conn.rollback();
                    return LeaveOrRemoveResult.NOT_A_MEMBER;
                }
                int memberCount = countMembers(conn, groupId);
                if (ROLE_ADMIN.equals(role)) {
                    int adminCount = countAdmins(conn, groupId);
                    if (adminCount <= 1) {
                        if (deleteGroupIfLastMember && memberCount <= 1) {
                            try (PreparedStatement delGrp = conn.prepareStatement("DELETE FROM chat_groups WHERE id = ?")) {
                                delGrp.setInt(1, groupId);
                                delGrp.executeUpdate();
                            }
                            conn.commit();
                            return LeaveOrRemoveResult.GROUP_DELETED;
                        }
                        conn.rollback();
                        return LeaveOrRemoveResult.LAST_ADMIN;
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM group_members WHERE group_id = ? AND user_id = ?")) {
                    ps.setInt(1, groupId);
                    ps.setInt(2, userId);
                    ps.executeUpdate();
                }
                conn.commit();
                return LeaveOrRemoveResult.REMOVED;
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(prevAuto);
            }
        }
    }

    public RoleChangeResult setRoleTransactional(int groupId, int userId, String newRole) throws SQLException {
        try (Connection conn = database.getConnection()) {
            boolean prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                String currentRole = getRole(conn, groupId, userId).orElse(null);
                if (currentRole == null) {
                    conn.rollback();
                    return RoleChangeResult.NOT_A_MEMBER;
                }
                if (currentRole.equals(newRole)) {
                    conn.rollback();
                    return RoleChangeResult.NO_CHANGE;
                }
                if (ROLE_ADMIN.equals(currentRole) && ROLE_MEMBER.equals(newRole)) {
                    if (countAdmins(conn, groupId) <= 1) {
                        conn.rollback();
                        return RoleChangeResult.LAST_ADMIN;
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE group_members SET role = ? WHERE group_id = ? AND user_id = ?")) {
                    ps.setString(1, newRole);
                    ps.setInt(2, groupId);
                    ps.setInt(3, userId);
                    ps.executeUpdate();
                }
                conn.commit();
                return RoleChangeResult.UPDATED;
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(prevAuto);
            }
        }
    }

    public Optional<String> getRole(int groupId, int userId) throws SQLException {
        try (Connection conn = database.getConnection()) {
            return getRole(conn, groupId, userId);
        }
    }

    private Optional<String> getRole(Connection conn, int groupId, int userId) throws SQLException {
        String sql = "SELECT role FROM group_members WHERE group_id = ? AND user_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            ps.setInt(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.ofNullable(rs.getString("role"));
                }
            }
        }
        return Optional.empty();
    }

    private int countAdmins(Connection conn, int groupId) throws SQLException {
        String sql = "SELECT COUNT(*) FROM group_members WHERE group_id = ? AND role = 'ADMIN'";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private int countMembers(Connection conn, int groupId) throws SQLException {
        String sql = "SELECT COUNT(*) FROM group_members WHERE group_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    public Optional<Instant> findJoinedAt(int groupId, int userId) throws SQLException {
        String sql = "SELECT joined_at FROM group_members WHERE group_id = ? AND user_id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            ps.setInt(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Timestamp ts = rs.getTimestamp("joined_at");
                    return Optional.of(ts != null ? ts.toInstant() : Instant.EPOCH);
                }
            }
        }
        return Optional.empty();
    }

    public boolean isMember(int groupId, int userId) throws SQLException {
        try (Connection conn = database.getConnection()) {
            return isMember(conn, groupId, userId);
        }
    }

    private boolean isMember(Connection conn, int groupId, int userId) throws SQLException {
        String sql = "SELECT 1 FROM group_members WHERE group_id = ? AND user_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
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

    public List<MemberRow> findMembersWithRoles(int groupId) throws SQLException {
        String sql = """
                SELECT u.username, gm.role
                FROM group_members gm
                JOIN users u ON u.id = gm.user_id
                WHERE gm.group_id = ?
                ORDER BY CASE WHEN gm.role = 'ADMIN' THEN 0 ELSE 1 END, u.username ASC
                """;
        List<MemberRow> rows = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new MemberRow(rs.getString("username"), rs.getString("role")));
                }
            }
        }
        return rows;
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

    public List<Group.GroupSummary> findUserGroupSummaries(int userId) throws SQLException {
        String sql = """
                SELECT cg.id, cg.name, cg.description, gm.role, gm.muted
                FROM group_members gm
                JOIN chat_groups cg ON cg.id = gm.group_id
                WHERE gm.user_id = ?
                ORDER BY cg.name ASC
                """;
        List<Group.GroupSummary> summaries = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    summaries.add(new Group.GroupSummary(
                            rs.getInt("id"),
                            rs.getString("name"),
                            rs.getString("description"),
                            rs.getString("role"),
                            rs.getBoolean("muted")
                    ));
                }
            }
        }
        return summaries;
    }

    public void updateInviteCode(int groupId, String newCode) throws SQLException {
        String sql = "UPDATE chat_groups SET invite_code = ? WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, newCode);
            ps.setInt(2, groupId);
            ps.executeUpdate();
        }
    }

    public void updateMute(int groupId, int userId, boolean muted) throws SQLException {
        String sql = "UPDATE group_members SET muted = ? WHERE group_id = ? AND user_id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setBoolean(1, muted);
            ps.setInt(2, groupId);
            ps.setInt(3, userId);
            ps.executeUpdate();
        }
    }

    public void updateGroupInfo(int groupId, String newName, String newDescription) throws SQLException {
        String sql = "UPDATE chat_groups SET name = ?, description = ? WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, newName);
            ps.setString(2, newDescription);
            ps.setInt(3, groupId);
            ps.executeUpdate();
        }
    }

    public int countPins(int groupId) throws SQLException {
        String sql = "SELECT COUNT(*) FROM pinned_messages WHERE group_id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    public boolean isPinned(int groupId, long messageId) throws SQLException {
        String sql = "SELECT 1 FROM pinned_messages WHERE group_id = ? AND message_id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            ps.setLong(2, messageId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public boolean addPin(int groupId, long messageId, int pinnedByUserId) throws SQLException {
        if (isPinned(groupId, messageId)) {
            return false;
        }
        String sql = "INSERT INTO pinned_messages (group_id, message_id, pinned_by, pinned_at) VALUES (?, ?, ?, ?)";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            ps.setLong(2, messageId);
            ps.setInt(3, pinnedByUserId);
            ps.setTimestamp(4, Timestamp.from(Instant.now()));
            return ps.executeUpdate() > 0;
        }
    }

    public boolean removePin(int groupId, long messageId) throws SQLException {
        String sql = "DELETE FROM pinned_messages WHERE group_id = ? AND message_id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            ps.setLong(2, messageId);
            return ps.executeUpdate() > 0;
        }
    }

    public List<Group.PinnedMessageInfo> findPins(int groupId) throws SQLException {
        String sql = """
                SELECT pm.message_id, su.username AS sender_name, m.content, pu.username AS pinned_by_name, pm.pinned_at
                FROM pinned_messages pm
                JOIN messages m ON m.id = pm.message_id
                JOIN users su ON su.id = m.sender_id
                JOIN users pu ON pu.id = pm.pinned_by
                WHERE pm.group_id = ? AND m.deleted_at IS NULL
                ORDER BY pm.pinned_at DESC, pm.message_id DESC
                """;
        List<Group.PinnedMessageInfo> pins = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Timestamp ts = rs.getTimestamp("pinned_at");
                    pins.add(new Group.PinnedMessageInfo(
                            rs.getLong("message_id"),
                            rs.getString("sender_name"),
                            Message.ReplyInfo.truncatePreview(rs.getString("content")),
                            rs.getString("pinned_by_name"),
                            ts != null ? ts.toInstant() : Instant.now()
                    ));
                }
            }
        }
        return pins;
    }
}
