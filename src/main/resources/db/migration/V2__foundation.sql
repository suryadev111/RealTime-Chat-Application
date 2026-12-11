-- ============================================================
-- V2 Foundation: Idempotent sends, user status, receipts, sessions
-- ============================================================

ALTER TABLE messages
    ADD COLUMN client_msg_id VARCHAR(36) NULL,
    ADD CONSTRAINT uq_messages_sender_client_msg_id UNIQUE (sender_id, client_msg_id);

ALTER TABLE users
    ADD COLUMN last_seen_at TIMESTAMP NULL,
    ADD COLUMN status ENUM('ACTIVE', 'SUSPENDED') NOT NULL DEFAULT 'ACTIVE';

CREATE TABLE IF NOT EXISTS message_status (
    message_id BIGINT                        NOT NULL,
    user_id    INT                           NOT NULL,
    status     ENUM('DELIVERED', 'READ')     NOT NULL,
    updated_at TIMESTAMP                     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (message_id, user_id),
    CONSTRAINT fk_ms_message
        FOREIGN KEY (message_id) REFERENCES messages (id) ON DELETE CASCADE,
    CONSTRAINT fk_ms_user
        FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS sessions (
    token_hash   CHAR(64)  PRIMARY KEY,
    user_id      INT       NOT NULL,
    created_at   TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at   TIMESTAMP NOT NULL,
    last_seen_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_sessions_user
        FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB;
