package com.surya.chat.db;

import com.surya.chat.util.Config;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Manages the JDBC connection pool via HikariCP.
 */
public final class Database implements AutoCloseable {

    private final HikariDataSource dataSource;
    private final boolean sqlite;

    public Database(Config config) {
        this.sqlite = config.getDbUrl().startsWith("jdbc:sqlite:");

        HikariConfig hikari = new HikariConfig();
        hikari.setJdbcUrl(config.getDbUrl());
        if (!sqlite) {
            hikari.setUsername(config.getDbUser());
            hikari.setPassword(config.getDbPassword());
            hikari.setConnectionInitSql("SET time_zone = '+00:00';");
        } else {
            hikari.setConnectionInitSql("PRAGMA foreign_keys = ON;");
        }
        hikari.setMaximumPoolSize(sqlite ? 1 : config.getDbPoolMaxSize());
        hikari.setPoolName("chat-db-pool");

        this.dataSource = new HikariDataSource(hikari);
    }

    public Connection getConnection() throws SQLException {
        return dataSource.getConnection();
    }

    public boolean isSqlite() {
        return sqlite;
    }

    /**
     * Initializes tables when using an embedded SQLite database (useful for local fallback and tests).
     */
    public void initializeSqliteSchema() throws SQLException {
        if (!sqlite) {
            return;
        }
        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS users (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        username VARCHAR(50) NOT NULL UNIQUE,
                        password_hash VARCHAR(100) NOT NULL,
                        created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS chat_groups (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        name VARCHAR(50) NOT NULL UNIQUE,
                        created_by INTEGER NOT NULL REFERENCES users(id),
                        created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS group_members (
                        group_id INTEGER NOT NULL REFERENCES chat_groups(id) ON DELETE CASCADE,
                        user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        joined_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        PRIMARY KEY (group_id, user_id)
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS messages (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        sender_id INTEGER NOT NULL REFERENCES users(id),
                        receiver_id INTEGER NULL REFERENCES users(id),
                        group_id INTEGER NULL REFERENCES chat_groups(id) ON DELETE CASCADE,
                        content TEXT NOT NULL,
                        sent_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        delivered BOOLEAN NOT NULL DEFAULT 0,
                        CONSTRAINT chk_msg_target CHECK (
                            (receiver_id IS NOT NULL AND group_id IS NULL) OR
                            (receiver_id IS NULL AND group_id IS NOT NULL)
                        )
                    )
                    """);
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_messages_receiver_delivered ON messages (receiver_id, delivered)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_messages_group_sent_at ON messages (group_id, sent_at)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_messages_pair_sent ON messages (sender_id, receiver_id, sent_at)");
        }
    }

    @Override
    public void close() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }
}
