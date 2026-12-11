package com.surya.chat.dao;

import com.surya.chat.db.Database;
import com.surya.chat.model.Attachment;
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
import java.util.Optional;

/**
 * Data access object for {@code messages} table operations.
 */
public class MessageDao {

    private static final String BASE_SELECT = """
            SELECT m.id, m.sender_id, u.username AS sender_username, m.receiver_id, m.group_id,
                   m.content, m.sent_at, m.delivered, m.client_msg_id,
                   m.reply_to_id, m.edited_at, m.deleted_at, m.attachment_id,
                   ru.username AS reply_from, r.content AS reply_content, r.deleted_at AS reply_deleted_at,
                   r.attachment_id AS reply_att_id,
                   a.original_name AS att_name, a.mime_type AS att_mime, a.size_bytes AS att_size,
                   a.thumb_stored_name AS att_thumb, a.deleted_at AS att_deleted_at
            FROM messages m
            JOIN users u ON u.id = m.sender_id
            LEFT JOIN messages r ON r.id = m.reply_to_id
            LEFT JOIN users ru ON ru.id = r.sender_id
            LEFT JOIN attachments a ON a.id = m.attachment_id
            """;

    private final Database database;

    public MessageDao(Database database) {
        this.database = database;
    }

    public Message saveDirectMessage(int senderId, String senderUsername, int receiverId, String content, boolean delivered)
            throws SQLException {
        return saveDirectMessage(senderId, senderUsername, receiverId, content, delivered, null, null);
    }

    public Message saveDirectMessage(
            int senderId,
            String senderUsername,
            int receiverId,
            String content,
            boolean delivered,
            String clientMsgId) throws SQLException {
        return saveDirectMessage(senderId, senderUsername, receiverId, content, delivered, clientMsgId, null);
    }

    public Message saveDirectMessage(
            int senderId,
            String senderUsername,
            int receiverId,
            String content,
            boolean delivered,
            String clientMsgId,
            Long replyToId) throws SQLException {
        return saveDirectMessage(senderId, senderUsername, receiverId, content, delivered, clientMsgId, replyToId, null);
    }

    public Message saveDirectMessage(
            int senderId,
            String senderUsername,
            int receiverId,
            String content,
            boolean delivered,
            String clientMsgId,
            Long replyToId,
            String attachmentId) throws SQLException {
        String sql = "INSERT INTO messages (sender_id, receiver_id, group_id, content, sent_at, delivered, client_msg_id, reply_to_id, attachment_id) "
                + "VALUES (?, ?, NULL, ?, ?, ?, ?, ?, ?)";
        Instant now = Instant.now();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, senderId);
            ps.setInt(2, receiverId);
            ps.setString(3, content);
            ps.setTimestamp(4, Timestamp.from(now));
            ps.setBoolean(5, delivered);
            if (clientMsgId != null && !clientMsgId.isBlank()) {
                ps.setString(6, clientMsgId);
            } else {
                ps.setNull(6, Types.VARCHAR);
            }
            if (replyToId != null) {
                ps.setLong(7, replyToId);
            } else {
                ps.setNull(7, Types.BIGINT);
            }
            if (attachmentId != null && !attachmentId.isBlank()) {
                ps.setString(8, attachmentId);
            } else {
                ps.setNull(8, Types.CHAR);
            }
            ps.executeUpdate();

            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    long id = keys.getLong(1);
                    return findById(conn, id).orElse(new Message(
                            id, senderId, senderUsername, receiverId, null, content, now, delivered, clientMsgId));
                }
            }
        }
        throw new SQLException("Failed to retrieve generated message id");
    }

    public Message saveGroupMessage(int senderId, String senderUsername, int groupId, String content) throws SQLException {
        return saveGroupMessage(senderId, senderUsername, groupId, content, null, null);
    }

    public Message saveGroupMessage(
            int senderId,
            String senderUsername,
            int groupId,
            String content,
            String clientMsgId) throws SQLException {
        return saveGroupMessage(senderId, senderUsername, groupId, content, clientMsgId, null);
    }

    public Message saveGroupMessage(
            int senderId,
            String senderUsername,
            int groupId,
            String content,
            String clientMsgId,
            Long replyToId) throws SQLException {
        return saveGroupMessage(senderId, senderUsername, groupId, content, clientMsgId, replyToId, null);
    }

    public Message saveGroupMessage(
            int senderId,
            String senderUsername,
            int groupId,
            String content,
            String clientMsgId,
            Long replyToId,
            String attachmentId) throws SQLException {
        String sql = "INSERT INTO messages (sender_id, receiver_id, group_id, content, sent_at, delivered, client_msg_id, reply_to_id, attachment_id) "
                + "VALUES (?, NULL, ?, ?, ?, ?, ?, ?, ?)";
        Instant now = Instant.now();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, senderId);
            ps.setInt(2, groupId);
            ps.setString(3, content);
            ps.setTimestamp(4, Timestamp.from(now));
            ps.setBoolean(5, true);
            if (clientMsgId != null && !clientMsgId.isBlank()) {
                ps.setString(6, clientMsgId);
            } else {
                ps.setNull(6, Types.VARCHAR);
            }
            if (replyToId != null) {
                ps.setLong(7, replyToId);
            } else {
                ps.setNull(7, Types.BIGINT);
            }
            if (attachmentId != null && !attachmentId.isBlank()) {
                ps.setString(8, attachmentId);
            } else {
                ps.setNull(8, Types.CHAR);
            }
            ps.executeUpdate();

            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    long id = keys.getLong(1);
                    return findById(conn, id).orElse(new Message(
                            id, senderId, senderUsername, null, groupId, content, now, true, clientMsgId));
                }
            }
        }
        throw new SQLException("Failed to retrieve generated group message id");
    }

    public Optional<Message> findById(long messageId) throws SQLException {
        try (Connection conn = database.getConnection()) {
            return findById(conn, messageId);
        }
    }

    private Optional<Message> findById(Connection conn, long messageId) throws SQLException {
        String sql = BASE_SELECT + " WHERE m.id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, messageId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapRow(rs));
                }
            }
        }
        return Optional.empty();
    }

    public Optional<Message> findBySenderAndClientMsgId(int senderId, String clientMsgId) throws SQLException {
        if (clientMsgId == null || clientMsgId.isBlank()) {
            return Optional.empty();
        }
        String sql = BASE_SELECT + " WHERE m.sender_id = ? AND m.client_msg_id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, senderId);
            ps.setString(2, clientMsgId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapRow(rs));
                }
            }
        }
        return Optional.empty();
    }

    public void editMessage(long messageId, String newContent, Instant editedAt) throws SQLException {
        String sql = "UPDATE messages SET content = ?, edited_at = ? WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, newContent);
            ps.setTimestamp(2, Timestamp.from(editedAt));
            ps.setLong(3, messageId);
            ps.executeUpdate();
        }
    }

    public void softDeleteMessage(long messageId, Instant deletedAt) throws SQLException {
        String sql = "UPDATE messages SET deleted_at = ?, content = '' WHERE id = ?";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.from(deletedAt));
            ps.setLong(2, messageId);
            ps.executeUpdate();
        }
    }

    public static boolean isUniqueConstraintViolation(SQLException e) {
        String state = e.getSQLState();
        int code = e.getErrorCode();
        return "23000".equals(state) || code == 1062 || code == 19;
    }

    public List<Message> findUndeliveredDirectMessages(int receiverId) throws SQLException {
        String sql = BASE_SELECT + """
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
        String sql = BASE_SELECT + """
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
        String sql = BASE_SELECT + """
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
        Timestamp editedTs = rs.getTimestamp("edited_at");
        Instant editedAt = editedTs != null ? editedTs.toInstant() : null;
        Timestamp deletedTs = rs.getTimestamp("deleted_at");
        Instant deletedAt = deletedTs != null ? deletedTs.toInstant() : null;

        long replyToVal = rs.getLong("reply_to_id");
        Message.ReplyInfo replyInfo = null;
        if (!rs.wasNull()) {
            boolean replyDeleted = rs.getTimestamp("reply_deleted_at") != null;
            String replyFrom = rs.getString("reply_from");
            String replyContent = rs.getString("reply_content");
            String replyAttId = rs.getString("reply_att_id");
            String preview = null;
            if (!replyDeleted) {
                if ((replyContent == null || replyContent.isEmpty()) && replyAttId != null) {
                    preview = "attachment";
                } else {
                    preview = Message.ReplyInfo.truncatePreview(replyContent);
                }
            }
            replyInfo = new Message.ReplyInfo(
                    replyToVal,
                    replyFrom != null ? replyFrom : "",
                    preview,
                    replyDeleted
            );
        }

        Message msg = new Message(
                rs.getLong("id"),
                rs.getInt("sender_id"),
                rs.getString("sender_username"),
                receiverId,
                groupId,
                rs.getString("content"),
                sentAt,
                rs.getBoolean("delivered"),
                rs.getString("client_msg_id"),
                replyInfo,
                editedAt,
                deletedAt
        );
        String attId = rs.getString("attachment_id");
        msg.setAttachmentId(attId);
        if (attId != null && deletedAt == null && rs.getTimestamp("att_deleted_at") == null) {
            String attMime = rs.getString("att_mime");
            if (attMime != null) {
                String attThumb = rs.getString("att_thumb");
                msg.setAttachment(new Attachment.Summary(
                        attId,
                        rs.getString("att_name"),
                        attMime,
                        rs.getLong("att_size"),
                        attThumb != null && !attThumb.isEmpty()
                ));
            }
        }
        return msg;
    }

    public List<Message> findByIds(List<Long> ids) throws SQLException {
        List<Message> results = new ArrayList<>();
        if (ids == null || ids.isEmpty()) {
            return results;
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        String sql = BASE_SELECT + " WHERE m.id IN (" + placeholders + ")";
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < ids.size(); i++) {
                ps.setLong(1 + i, ids.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    results.add(mapRow(rs));
                }
            }
        }
        return results;
    }

    public List<Long> findDirectMessageIdsUpTo(int senderId, int receiverId, long upToMessageId) throws SQLException {
        String sql = """
                SELECT id FROM messages
                WHERE group_id IS NULL
                  AND sender_id = ? AND receiver_id = ?
                  AND id <= ?
                  AND deleted_at IS NULL
                ORDER BY id ASC
                """;
        List<Long> ids = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, senderId);
            ps.setInt(2, receiverId);
            ps.setLong(3, upToMessageId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong("id"));
                }
            }
        }
        return ids;
    }

    public List<Long> findGroupMessageIdsUpTo(int groupId, int readerId, Instant joinedAt, long upToMessageId)
            throws SQLException {
        String sql = """
                SELECT id FROM messages
                WHERE group_id = ?
                  AND sender_id <> ?
                  AND id <= ?
                  AND sent_at >= ?
                  AND deleted_at IS NULL
                ORDER BY id ASC
                """;
        List<Long> ids = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, groupId);
            ps.setInt(2, readerId);
            ps.setLong(3, upToMessageId);
            ps.setTimestamp(4, Timestamp.from(joinedAt));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong("id"));
                }
            }
        }
        return ids;
    }

    public record SearchHit(
            long messageId,
            String conversation,
            String sender,
            String snippet,
            Instant sentAt
    ) {
    }

    public List<SearchHit> searchMessages(
            int callerId,
            Integer targetDirectUserId,
            Integer targetGroupId,
            String query,
            Instant from,
            Instant to,
            Long beforeId,
            int limit) throws SQLException {
        StringBuilder sql = new StringBuilder("""
                SELECT m.id, m.sender_id, su.username AS sender_username,
                       m.receiver_id, ru.username AS receiver_username,
                       m.group_id, cg.name AS group_name,
                       m.content, m.sent_at, a.original_name AS att_name
                FROM messages m
                JOIN users su ON su.id = m.sender_id
                LEFT JOIN users ru ON ru.id = m.receiver_id
                LEFT JOIN chat_groups cg ON cg.id = m.group_id
                LEFT JOIN attachments a ON a.id = m.attachment_id AND a.deleted_at IS NULL
                WHERE m.deleted_at IS NULL
                """);

        List<Object> params = new ArrayList<>();
        if (targetDirectUserId != null) {
            sql.append(" AND m.group_id IS NULL AND ((m.sender_id = ? AND m.receiver_id = ?) OR (m.sender_id = ? AND m.receiver_id = ?))");
            params.add(callerId);
            params.add(targetDirectUserId);
            params.add(targetDirectUserId);
            params.add(callerId);
        } else if (targetGroupId != null) {
            sql.append(" AND m.group_id = ? AND EXISTS (SELECT 1 FROM group_members gm WHERE gm.group_id = m.group_id AND gm.user_id = ? AND m.sent_at >= gm.joined_at)");
            params.add(targetGroupId);
            params.add(callerId);
        } else {
            sql.append(" AND (m.sender_id = ? OR m.receiver_id = ? OR EXISTS (SELECT 1 FROM group_members gm WHERE gm.group_id = m.group_id AND gm.user_id = ? AND m.sent_at >= gm.joined_at))");
            params.add(callerId);
            params.add(callerId);
            params.add(callerId);
        }

        String likePattern = "%" + escapeLike(query.toLowerCase(java.util.Locale.ROOT)) + "%";
        if (!database.isSqlite()) {
            String ftQuery = toSafeBooleanFulltext(query);
            if (!ftQuery.isEmpty()) {
                sql.append(" AND (MATCH(m.content) AGAINST (? IN BOOLEAN MODE) OR LOWER(COALESCE(a.original_name, '')) LIKE ? ESCAPE '!')");
                params.add(ftQuery);
                params.add(likePattern);
            } else {
                sql.append(" AND (LOWER(m.content) LIKE ? ESCAPE '!' OR LOWER(COALESCE(a.original_name, '')) LIKE ? ESCAPE '!')");
                params.add(likePattern);
                params.add(likePattern);
            }
        } else {
            sql.append(" AND (LOWER(m.content) LIKE ? ESCAPE '!' OR LOWER(COALESCE(a.original_name, '')) LIKE ? ESCAPE '!')");
            params.add(likePattern);
            params.add(likePattern);
        }

        if (from != null) {
            sql.append(" AND m.sent_at >= ?");
            params.add(Timestamp.from(from));
        }
        if (to != null) {
            sql.append(" AND m.sent_at <= ?");
            params.add(Timestamp.from(to));
        }
        if (beforeId != null && beforeId > 0) {
            sql.append(" AND m.id < ?");
            params.add(beforeId);
        }

        sql.append(" ORDER BY m.id DESC LIMIT ?");
        params.add(limit);

        List<SearchHit> hits = new ArrayList<>();
        try (Connection conn = database.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            for (int i = 0; i < params.size(); i++) {
                Object p = params.get(i);
                if (p instanceof Integer iv) ps.setInt(i + 1, iv);
                else if (p instanceof Long lv) ps.setLong(i + 1, lv);
                else if (p instanceof Timestamp ts) ps.setTimestamp(i + 1, ts);
                else ps.setString(i + 1, String.valueOf(p));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String grpName = rs.getString("group_name");
                    String conv;
                    if (grpName != null) {
                        conv = "group:" + grpName;
                    } else {
                        int sId = rs.getInt("sender_id");
                        String other = (sId == callerId) ? rs.getString("receiver_username") : rs.getString("sender_username");
                        conv = "user:" + (other != null ? other : "");
                    }
                    String content = rs.getString("content");
                    String attName = rs.getString("att_name");
                    String textForSnippet = (content != null && !content.isEmpty())
                            ? content
                            : (attName != null ? attName : "");
                    String snippet = buildSnippet(textForSnippet, query);
                    Timestamp ts = rs.getTimestamp("sent_at");
                    hits.add(new SearchHit(
                            rs.getLong("id"),
                            conv,
                            rs.getString("sender_username"),
                            snippet,
                            ts != null ? ts.toInstant() : Instant.now()
                    ));
                }
            }
        }
        return hits;
    }

    private static String escapeLike(String s) {
        return s.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private static String toSafeBooleanFulltext(String raw) {
        String cleaned = raw.replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        if (cleaned.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String tok : cleaned.split("\\s+")) {
            if (tok.length() >= 2) {
                if (sb.length() > 0) sb.append(' ');
                sb.append('+').append(tok).append('*');
            }
        }
        return sb.toString();
    }

    private static String buildSnippet(String text, String query) {
        if (text == null) return "";
        String flat = text.replace('\r', ' ').replace('\n', ' ').trim();
        if (flat.length() <= 140) return flat;
        int idx = flat.toLowerCase(java.util.Locale.ROOT).indexOf(query.toLowerCase(java.util.Locale.ROOT));
        if (idx < 0) return flat.substring(0, 137) + "...";
        int start = Math.max(0, idx - 40);
        int end = Math.min(flat.length(), start + 137);
        String sub = flat.substring(start, end);
        return (start > 0 ? "..." : "") + sub + (end < flat.length() ? "..." : "");
    }
}
