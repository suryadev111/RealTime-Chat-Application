-- ============================================================
-- V4: Reply, edit, and soft-delete columns on messages
-- ============================================================

ALTER TABLE messages
    ADD COLUMN reply_to_id BIGINT NULL,
    ADD COLUMN edited_at TIMESTAMP NULL,
    ADD COLUMN deleted_at TIMESTAMP NULL,
    ADD INDEX idx_messages_reply_to_id (reply_to_id),
    ADD CONSTRAINT fk_messages_reply_to
        FOREIGN KEY (reply_to_id) REFERENCES messages (id) ON DELETE SET NULL;
