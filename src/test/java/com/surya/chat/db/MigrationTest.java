package com.surya.chat.db;

import com.surya.chat.util.Config;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MigrationTest {

    @Test
    void migratesRealisticV1DatabaseAndMidPhaseDatabaseWithoutDataLoss() throws Exception {
        Config base = Config.load();
        Assumptions.assumeFalse(base.getDbUrl().startsWith("jdbc:sqlite:"), "MySQL required for Flyway V1->V9 migration test");

        String testDb1 = "chat_app_mig_v1_" + System.currentTimeMillis();
        String testDb2 = "chat_app_mig_v5_" + System.currentTimeMillis();
        String baseServerUrl = base.getDbUrl().substring(0, base.getDbUrl().indexOf("/chat_app"))
                + "/?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&allowMultiQueries=true";

        try (Connection adminConn = DriverManager.getConnection(baseServerUrl, base.getDbUser(), base.getDbPassword());
             Statement stmt = adminConn.createStatement()) {
            stmt.execute("CREATE DATABASE " + testDb1 + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            stmt.execute("CREATE DATABASE " + testDb2 + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        } catch (SQLException e) {
            Assumptions.assumeTrue(false, "Skipping MySQL migration test: " + e.getMessage());
            return;
        }

        try {
            verifyFullV1ToV9(base, testDb1);
            verifyMidPhaseV5ToV9(base, testDb2);
        } finally {
            try (Connection adminConn = DriverManager.getConnection(baseServerUrl, base.getDbUser(), base.getDbPassword());
                 Statement stmt = adminConn.createStatement()) {
                stmt.execute("DROP DATABASE IF EXISTS " + testDb1);
                stmt.execute("DROP DATABASE IF EXISTS " + testDb2);
            } catch (SQLException ignored) {
            }
        }
    }

    private void verifyFullV1ToV9(Config base, String testDb) throws Exception {
        String testDbUrl = base.getDbUrl().replace("/chat_app", "/" + testDb);
        String v1Sql;
        try (InputStream in = getClass().getResourceAsStream("/db/migration/V1__baseline.sql")) {
            v1Sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }

        try (Connection v1Conn = DriverManager.getConnection(testDbUrl + "&allowMultiQueries=true", base.getDbUser(), base.getDbPassword());
             Statement stmt = v1Conn.createStatement()) {
            stmt.execute(v1Sql);
            stmt.execute("INSERT INTO users (username, password_hash) VALUES "
                    + "('alice', '$2a$12$hash1'), ('bob', '$2a$12$hash2'), ('charlie', '$2a$12$hash3'), ('dave', '$2a$12$hash4')");
            stmt.execute("INSERT INTO chat_groups (name, created_by) VALUES ('team', 1), ('ops', 3)");
            stmt.execute("INSERT INTO group_members (group_id, user_id) VALUES (1, 1), (1, 2), (1, 3), (2, 3), (2, 4)");
            stmt.execute("INSERT INTO messages (sender_id, receiver_id, content, delivered) VALUES "
                    + "(1, 2, 'hello bob (delivered)', TRUE), "
                    + "(2, 1, 'hello alice (undelivered)', FALSE)");
            stmt.execute("INSERT INTO messages (sender_id, group_id, content, delivered) VALUES "
                    + "(1, 1, 'hello team', FALSE), "
                    + "(3, 2, 'hello ops', FALSE)");
        }

        try (Database db = new Database(Config.of(0, testDbUrl, base.getDbUser(), base.getDbPassword(), 2))) {
            MigrateResult result = db.migrate();
            assertEquals("9", result.targetSchemaVersion);

            try (Connection conn = db.getConnection(); Statement stmt = conn.createStatement()) {
                assertEquals(4, count(stmt, "SELECT COUNT(*) FROM users"));
                assertEquals(2, count(stmt, "SELECT COUNT(*) FROM chat_groups"));
                assertEquals(5, count(stmt, "SELECT COUNT(*) FROM group_members"));
                assertEquals(4, count(stmt, "SELECT COUNT(*) FROM messages"));

                // Spot-check IDs and content preserved
                try (ResultSet rs = stmt.executeQuery("SELECT id, content, client_msg_id FROM messages ORDER BY id")) {
                    assertTrue(rs.next());
                    assertEquals(1L, rs.getLong("id"));
                    assertEquals("hello bob (delivered)", rs.getString("content"));
                    assertNull(rs.getString("client_msg_id"));

                    assertTrue(rs.next());
                    assertEquals(2L, rs.getLong("id"));
                    assertEquals("hello alice (undelivered)", rs.getString("content"));
                }

                // Delivered-to-status mapping: msg 1 (delivered=TRUE) -> DELIVERED for receiver 2; msg 2 (delivered=FALSE) -> no row
                assertEquals(1, count(stmt, "SELECT COUNT(*) FROM message_status"));
                try (ResultSet rs = stmt.executeQuery("SELECT user_id, status FROM message_status WHERE message_id = 1")) {
                    assertTrue(rs.next());
                    assertEquals(2, rs.getInt("user_id"));
                    assertEquals("DELIVERED", rs.getString("status"));
                }
                assertEquals(0, count(stmt, "SELECT COUNT(*) FROM message_status WHERE message_id = 2"));

                // V6 backfill: creators (alice in team, charlie in ops) -> ADMIN; others -> MEMBER
                try (ResultSet rs = stmt.executeQuery("SELECT role, muted FROM group_members WHERE group_id = 1 AND user_id = 1")) {
                    assertTrue(rs.next());
                    assertEquals("ADMIN", rs.getString("role"));
                    assertFalse(rs.getBoolean("muted"));
                }
                try (ResultSet rs = stmt.executeQuery("SELECT role FROM group_members WHERE group_id = 1 AND user_id = 2")) {
                    assertTrue(rs.next());
                    assertEquals("MEMBER", rs.getString("role"));
                }
                try (ResultSet rs = stmt.executeQuery("SELECT role FROM group_members WHERE group_id = 2 AND user_id = 3")) {
                    assertTrue(rs.next());
                    assertEquals("ADMIN", rs.getString("role"));
                }
                try (ResultSet rs = stmt.executeQuery("SELECT role FROM group_members WHERE group_id = 2 AND user_id = 4")) {
                    assertTrue(rs.next());
                    assertEquals("MEMBER", rs.getString("role"));
                }

                // Invite codes generated for all groups
                assertEquals(2, count(stmt, "SELECT COUNT(DISTINCT invite_code) FROM chat_groups WHERE LENGTH(invite_code) >= 10"));

                // All Phase 2.0-2.4 tables queryable
                assertEquals(0, count(stmt, "SELECT COUNT(*) FROM sessions"));
                assertEquals(0, count(stmt, "SELECT COUNT(*) FROM pinned_messages"));
                assertEquals(0, count(stmt, "SELECT COUNT(*) FROM attachments"));
                assertEquals(0, count(stmt, "SELECT COUNT(*) FROM blocked_users"));
                assertEquals(0, count(stmt, "SELECT COUNT(*) FROM conversation_settings"));
            }
        }
    }

    private void verifyMidPhaseV5ToV9(Config base, String testDb) throws Exception {
        String testDbUrl = base.getDbUrl().replace("/chat_app", "/" + testDb);
        String v1Sql;
        try (InputStream in = getClass().getResourceAsStream("/db/migration/V1__baseline.sql")) {
            v1Sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }

        try (Connection v1Conn = DriverManager.getConnection(testDbUrl + "&allowMultiQueries=true", base.getDbUser(), base.getDbPassword());
             Statement stmt = v1Conn.createStatement()) {
            stmt.execute(v1Sql);
            stmt.execute("INSERT INTO users (username, password_hash) VALUES ('alice', '$2a$12$hash1'), ('bob', '$2a$12$hash2')");
            stmt.execute("INSERT INTO chat_groups (name, created_by) VALUES ('legacy', 1)");
            stmt.execute("INSERT INTO group_members (group_id, user_id) VALUES (1, 1), (1, 2)");
            stmt.execute("INSERT INTO messages (sender_id, receiver_id, content, delivered) VALUES (1, 2, 'v1 msg', TRUE)");
        }

        // Migrate first to V5 (after reactions), add a V5 reaction, then migrate to V9
        Flyway.configure()
                .dataSource(testDbUrl, base.getDbUser(), base.getDbPassword())
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .baselineVersion("1")
                .target("5")
                .load()
                .migrate();

        try (Connection v5Conn = DriverManager.getConnection(testDbUrl, base.getDbUser(), base.getDbPassword());
             Statement stmt = v5Conn.createStatement()) {
            stmt.execute("INSERT INTO reactions (message_id, user_id, emoji) VALUES (1, 2, '👍')");
        }

        try (Database db = new Database(Config.of(0, testDbUrl, base.getDbUser(), base.getDbPassword(), 2))) {
            MigrateResult result = db.migrate();
            assertEquals("9", result.targetSchemaVersion);

            try (Connection conn = db.getConnection(); Statement stmt = conn.createStatement()) {
                assertEquals(1, count(stmt, "SELECT COUNT(*) FROM reactions WHERE message_id = 1 AND user_id = 2"));
                assertEquals(1, count(stmt, "SELECT COUNT(*) FROM message_status WHERE message_id = 1 AND status = 'DELIVERED'"));
                assertEquals(1, count(stmt, "SELECT COUNT(*) FROM group_members WHERE group_id = 1 AND user_id = 1 AND role = 'ADMIN'"));
            }
        }
    }

    private static int count(Statement stmt, String sql) throws SQLException {
        try (ResultSet rs = stmt.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }
}
