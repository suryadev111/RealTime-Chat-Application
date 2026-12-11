package com.surya.chat.dao;

import com.surya.chat.db.Database;
import com.surya.chat.model.User;
import com.surya.chat.util.Config;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchEscapingTest {

    @TempDir
    Path tempDir;

    @Test
    void escapingAndInjectionSafeOnSqlite() throws Exception {
        String dbUrl = "jdbc:sqlite:" + tempDir.resolve("esc.db");
        Config cfg = Config.builder(0, dbUrl, "", "", 30).build();
        try (Database db = new Database(cfg)) {
            db.migrate();
            runEscapingMatrix(db, false);
        }
    }

    @Test
    void escapingFulltextAndInjectionSafeOnMysql8() throws Exception {
        Config base;
        try {
            base = Config.load();
        } catch (Exception e) {
            Assumptions.assumeTrue(false, "config.properties not available: " + e.getMessage());
            return;
        }
        String user = base.getDbUser();
        String pass = base.getDbPassword();
        String baseServerUrl = "jdbc:mysql://localhost:3306/?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
        String dbName = "chat_app_esc_test_" + System.currentTimeMillis();

        try (Connection c = DriverManager.getConnection(baseServerUrl, user, pass);
             Statement st = c.createStatement()) {
            st.executeUpdate("CREATE DATABASE " + dbName);
        } catch (Exception e) {
            Assumptions.assumeTrue(false, "MySQL 8 not reachable: " + e.getMessage());
            return;
        }

        String testUrl = "jdbc:mysql://localhost:3306/" + dbName
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
        try (Database db = new Database(Config.builder(0, testUrl, user, pass, 30).build())) {
            db.migrate();
            runEscapingMatrix(db, true);
        } finally {
            try (Connection c = DriverManager.getConnection(baseServerUrl, user, pass);
                 Statement st = c.createStatement()) {
                st.executeUpdate("DROP DATABASE IF EXISTS " + dbName);
            }
        }
    }

    private void runEscapingMatrix(Database db, boolean isMysql) throws Exception {
        UserDao userDao = new UserDao(db);
        MessageDao messageDao = new MessageDao(db);

        User alice = userDao.create("alice", "hash");
        User bobDev = userDao.create("bob_dev", "hash");
        User bangUser = userDao.create("alert.usr", "hash");
        userDao.updateProfile(bangUser.getId(), "Alert! User", null, null);
        User normal = userDao.create("charlie", "hash");

        // 1. Wildcard-only queries must not widen results
        assertEquals(0, userDao.searchUsers(alice.getId(), "%%", 20).size());
        assertEquals(0, userDao.searchUsers(alice.getId(), "__", 20).size());

        // 2. Literal '_' matches bob_dev only, not charlie
        List<User> under = userDao.searchUsers(alice.getId(), "bob_", 20);
        assertEquals(1, under.size());
        assertEquals("bob_dev", under.get(0).getUsername());

        // 3. Literal '!' in display name is findable and not treated as escape char
        List<User> bang = userDao.searchUsers(alice.getId(), "Alert!", 20);
        assertEquals(1, bang.size());
        assertEquals("alert.usr", bang.get(0).getUsername());

        // 4. Special chars & SQL injection strings in user search do not throw or widen
        assertEquals(0, userDao.searchUsers(alice.getId(), "%_!\\'\"", 20).size());
        assertEquals(0, userDao.searchUsers(alice.getId(), "' OR 1=1 --", 20).size());
        assertEquals(0, userDao.searchUsers(alice.getId(), "\"; DROP TABLE users; --", 20).size());

        // Messages for search matrix
        messageDao.saveDirectMessage(alice.getId(), "alice", normal.getId(), "plain normal message", false, null, null, null);
        messageDao.saveDirectMessage(alice.getId(), "alice", normal.getId(), "discount 50% off_today!", false, null, null, null);
        messageDao.saveDirectMessage(alice.getId(), "alice", normal.getId(), "literal ! bang check", false, null, null, null);
        messageDao.saveDirectMessage(alice.getId(), "alice", normal.getId(), "quotes 'single' and \"double\" \\slash", false, null, null, null);

        // 5. Wildcard-only message search returns nothing
        assertEquals(0, messageDao.searchMessages(alice.getId(), normal.getId(), null, "%%", null, null, null, 50).size());
        assertEquals(0, messageDao.searchMessages(alice.getId(), normal.getId(), null, "__", null, null, null, 50).size());

        // 6. Literal '!' in message is findable
        List<MessageDao.SearchHit> bangHits = messageDao.searchMessages(
                alice.getId(), normal.getId(), null, "!", null, null, null, 50);
        assertEquals(2, bangHits.size(), "Expected the two messages containing literal '!'");

        // 7. Special chars %, _, !, \, ', " do not widen or throw
        assertEquals(0, messageDao.searchMessages(alice.getId(), normal.getId(), null, "%_!\\'\"", null, null, null, 50).size());

        // 8. SQL injection strings treated as plain text
        assertEquals(0, messageDao.searchMessages(alice.getId(), normal.getId(), null, "' OR 1=1 --", null, null, null, 50).size());
        assertEquals(0, messageDao.searchMessages(alice.getId(), normal.getId(), null, "\"; DROP TABLE users; --", null, null, null, 50).size());

        // 9. FULLTEXT boolean operators do not throw or widen
        assertEquals(0, messageDao.searchMessages(alice.getId(), normal.getId(), null, "+ - * \" ( ) < > ~ @", null, null, null, 50).size());
        List<MessageDao.SearchHit> opHits = messageDao.searchMessages(
                alice.getId(), normal.getId(), null, "+discount* -off_today", null, null, null, 50);
        if (isMysql) {
            // Operators stripped -> "+discount* +off_today*" requires both tokens, matches only the discount message
            assertTrue(opHits.size() <= 1);
        } else {
            assertEquals(0, opHits.size());
        }

        // Confirm users table still intact after SQLi strings
        assertTrue(userDao.findByUsername("alice").isPresent());
    }
}
