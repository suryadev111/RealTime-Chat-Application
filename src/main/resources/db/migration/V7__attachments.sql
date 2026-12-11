-- ============================================================
-- V7 Attachments: file & image uploads linked to messages
-- ============================================================

CREATE TABLE IF NOT EXISTS attachments (
    id                CHAR(36)     PRIMARY KEY,
    uploader_id       INT          NOT NULL,
    original_name     VARCHAR(255) NOT NULL,
    stored_name       VARCHAR(128) NOT NULL UNIQUE,
    thumb_stored_name VARCHAR(128) NULL UNIQUE,
    mime_type         VARCHAR(128) NOT NULL,
    size_bytes        BIGINT       NOT NULL,
    sha256            CHAR(64)     NOT NULL,
    attached          BOOLEAN      NOT NULL DEFAULT FALSE,
    deleted_at        TIMESTAMP    NULL,
    created_at        TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_attachments_uploader
        FOREIGN KEY (uploader_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE INDEX idx_attachments_cleanup ON attachments (attached, created_at);
CREATE INDEX idx_attachments_uploader ON attachments (uploader_id);

ALTER TABLE messages
    ADD COLUMN attachment_id CHAR(36) NULL,
    ADD CONSTRAINT uq_messages_attachment_id UNIQUE (attachment_id),
    ADD CONSTRAINT fk_messages_attachment
        FOREIGN KEY (attachment_id) REFERENCES attachments (id) ON DELETE SET NULL;
