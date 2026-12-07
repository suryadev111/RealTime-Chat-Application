package com.surya.chat.service;

import com.surya.chat.dao.UserDao;
import com.surya.chat.db.Database;
import com.surya.chat.model.User;
import com.surya.chat.util.Config;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AuthServiceTest {

    @TempDir
    Path tempDir;

    private Database database;
    private AuthService authService;

    @BeforeEach
    void setUp() throws SQLException {
        String dbUrl = "jdbc:sqlite:" + tempDir.resolve("auth-test.db");
        database = new Database(Config.of(0, dbUrl, "", "", 1));
        database.initializeSqliteSchema();
        authService = new AuthService(new UserDao(database));
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    @Test
    void registersAndAuthenticatesWithBcrypt() throws SQLException {
        User created = authService.register("alice", "s3cr3t");
        assertEquals("alice", created.getUsername());
        assertNotEquals("s3cr3t", created.getPasswordHash());

        User loggedIn = authService.authenticate("alice", "s3cr3t");
        assertEquals(created.getId(), loggedIn.getId());
    }

    @Test
    void rejectsDuplicateUsernameAndWrongPassword() throws SQLException {
        authService.register("alice", "s3cr3t");

        assertThrows(IllegalArgumentException.class, () -> authService.register("alice", "other"));
        assertThrows(IllegalArgumentException.class, () -> authService.authenticate("alice", "wrong"));
        assertThrows(IllegalArgumentException.class, () -> authService.authenticate("missing", "s3cr3t"));
    }
}
