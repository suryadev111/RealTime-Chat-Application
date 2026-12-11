-- ============================================================
-- V5 Reactions & Privacy (send_read_receipts)
-- ============================================================

ALTER TABLE users
    ADD COLUMN send_read_receipts BOOLEAN NOT NULL DEFAULT TRUE;

CREATE TABLE IF NOT EXISTS reactions (
    message_id BIGINT      NOT NULL,
    user_id    INT         NOT NULL,
    emoji      VARCHAR(16) NOT NULL,
    created_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (message_id, user_id, emoji),
    INDEX idx_reactions_message_id (message_id),
    CONSTRAINT fk_reactions_message
        FOREIGN KEY (message_id) REFERENCES messages (id) ON DELETE CASCADE,
    CONSTRAINT fk_reactions_user
        FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE INDEX idx_message_status_user_status ON message_status (user_id, status);
