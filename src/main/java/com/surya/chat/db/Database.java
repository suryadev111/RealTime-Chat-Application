package com.surya.chat.db;

import com.surya.chat.util.Config;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;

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

    public record PoolStats(int totalConnections, int activeConnections, int idleConnections, int threadsAwaitingConnection) {
    }

    public PoolStats getPoolStats() {
        com.zaxxer.hikari.HikariPoolMXBean mxBean = dataSource.getHikariPoolMXBean();
        if (mxBean == null) {
            return new PoolStats(0, 0, 0, 0);
        }
        return new PoolStats(
                mxBean.getTotalConnections(),
                mxBean.getActiveConnections(),
                mxBean.getIdleConnections(),
                mxBean.getThreadsAwaitingConnection()
        );
    }

    /**
     * Runs versioned schema migrations on startup. For MySQL, Flyway adopts existing
     * v1 databases via {@code baselineOnMigrate} at version 1.
     */
    public MigrateResult migrate() throws SQLException {
        if (sqlite) {
            initializeSqliteSchema();
            return null;
        }
        return Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .baselineVersion("1")
                .load()
                .migrate();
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
                        created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        last_seen_at TIMESTAMP NULL,
                        status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
                        send_read_receipts BOOLEAN NOT NULL DEFAULT 1,
                        display_name VARCHAR(60) NULL,
                        bio VARCHAR(280) NULL,
                        avatar_attachment_id CHAR(36) NULL,
                        sound_enabled BOOLEAN NOT NULL DEFAULT 1,
                        desktop_notifications BOOLEAN NOT NULL DEFAULT 1,
                        notify_only_mentions_or_dms BOOLEAN NOT NULL DEFAULT 0,
                        unarchive_on_message BOOLEAN NOT NULL DEFAULT 0
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS chat_groups (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        name VARCHAR(50) NOT NULL UNIQUE,
                        created_by INTEGER NOT NULL REFERENCES users(id),
                        created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        description VARCHAR(280) NULL,
                        invite_code VARCHAR(32) NOT NULL UNIQUE,
                        avatar_path VARCHAR(255) NULL
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS group_members (
                        group_id INTEGER NOT NULL REFERENCES chat_groups(id) ON DELETE CASCADE,
                        user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        joined_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        role VARCHAR(16) NOT NULL DEFAULT 'MEMBER',
                        muted BOOLEAN NOT NULL DEFAULT 0,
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
                        client_msg_id VARCHAR(36) NULL,
                        reply_to_id BIGINT NULL REFERENCES messages(id) ON DELETE SET NULL,
                        edited_at TIMESTAMP NULL,
                        deleted_at TIMESTAMP NULL,
                        attachment_id CHAR(36) NULL REFERENCES attachments(id) ON DELETE SET NULL,
                        CONSTRAINT chk_msg_target CHECK (
                            (receiver_id IS NOT NULL AND group_id IS NULL) OR
                            (receiver_id IS NULL AND group_id IS NOT NULL)
                        )
                    )
                    """);
            stmt.execute("CREATE UNIQUE INDEX IF NOT EXISTS uq_messages_sender_client_msg_id ON messages (sender_id, client_msg_id)");
            stmt.execute("CREATE UNIQUE INDEX IF NOT EXISTS uq_messages_attachment_id ON messages (attachment_id)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_messages_reply_to_id ON messages (reply_to_id)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_messages_receiver_delivered ON messages (receiver_id, delivered)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_messages_group_sent_at ON messages (group_id, sent_at)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_messages_pair_sent ON messages (sender_id, receiver_id, sent_at)");
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS message_status (
                        message_id INTEGER NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
                        user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        status VARCHAR(16) NOT NULL,
                        updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        PRIMARY KEY (message_id, user_id)
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS sessions (
                        token_hash CHAR(64) PRIMARY KEY,
                        user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        expires_at TIMESTAMP NOT NULL,
                        last_seen_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        device_label VARCHAR(100) NULL
                    )
                    """);
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_sessions_user_expires ON sessions (user_id, expires_at)");
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS reactions (
                        message_id INTEGER NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
                        user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        emoji VARCHAR(16) NOT NULL,
                        created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        PRIMARY KEY (message_id, user_id, emoji)
                    )
                    """);
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_reactions_message_id ON reactions (message_id)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_message_status_user_status ON message_status (user_id, status)");
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS pinned_messages (
                        group_id INTEGER NOT NULL REFERENCES chat_groups(id) ON DELETE CASCADE,
                        message_id INTEGER NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
                        pinned_by INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        pinned_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        PRIMARY KEY (group_id, message_id)
                    )
                    """);
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_pinned_messages_group_at ON pinned_messages (group_id, pinned_at)");
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS attachments (
                        id CHAR(36) PRIMARY KEY,
                        uploader_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        original_name VARCHAR(255) NOT NULL,
                        stored_name VARCHAR(128) NOT NULL UNIQUE,
                        thumb_stored_name VARCHAR(128) NULL UNIQUE,
                        mime_type VARCHAR(128) NOT NULL,
                        size_bytes BIGINT NOT NULL,
                        sha256 CHAR(64) NOT NULL,
                        attached BOOLEAN NOT NULL DEFAULT 0,
                        deleted_at TIMESTAMP NULL,
                        created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
                    )
                    """);
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_attachments_cleanup ON attachments (attached, created_at)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_attachments_uploader ON attachments (uploader_id)");
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS blocked_users (
                        blocker_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        blocked_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        PRIMARY KEY (blocker_id, blocked_id)
                    )
                    """);
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_blocked_users_blocked ON blocked_users (blocked_id)");
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS conversation_settings (
                        user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        conversation VARCHAR(128) NOT NULL,
                        muted BOOLEAN NOT NULL DEFAULT 0,
                        archived BOOLEAN NOT NULL DEFAULT 0,
                        updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        PRIMARY KEY (user_id, conversation)
                    )
                    """);
        }
    }

    @Override
    public void close() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }
}
