-- ============================================================
-- V8 People, Search & Settings: blocking, conversation_settings,
-- user profile & notification preferences, and FULLTEXT message search
-- ============================================================

ALTER TABLE users
    ADD COLUMN display_name VARCHAR(60) NULL,
    ADD COLUMN bio VARCHAR(280) NULL,
    ADD COLUMN avatar_attachment_id CHAR(36) NULL,
    ADD COLUMN sound_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN desktop_notifications BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN notify_only_mentions_or_dms BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN unarchive_on_message BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT fk_users_avatar_attachment
        FOREIGN KEY (avatar_attachment_id) REFERENCES attachments (id) ON DELETE SET NULL;

CREATE TABLE IF NOT EXISTS blocked_users (
    blocker_id INT       NOT NULL,
    blocked_id INT       NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (blocker_id, blocked_id),
    CONSTRAINT fk_blocked_blocker
        FOREIGN KEY (blocker_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_blocked_target
        FOREIGN KEY (blocked_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE INDEX idx_blocked_users_blocked ON blocked_users (blocked_id);

CREATE TABLE IF NOT EXISTS conversation_settings (
    user_id      INT          NOT NULL,
    conversation VARCHAR(128) NOT NULL,
    muted        BOOLEAN      NOT NULL DEFAULT FALSE,
    archived     BOOLEAN      NOT NULL DEFAULT FALSE,
    updated_at   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id, conversation),
    CONSTRAINT fk_conv_settings_user
        FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB;

INSERT INTO conversation_settings (user_id, conversation, muted, archived)
SELECT gm.user_id, CONCAT('group:', g.name), gm.muted, FALSE
FROM group_members gm
JOIN chat_groups g ON g.id = gm.group_id
WHERE gm.muted = TRUE
ON DUPLICATE KEY UPDATE muted = VALUES(muted);

CREATE FULLTEXT INDEX idx_messages_content_ft ON messages (content);
