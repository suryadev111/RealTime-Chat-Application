-- ============================================================
-- V6 Groups: roles, mute, invite codes, description, pins
-- ============================================================

ALTER TABLE chat_groups
    ADD COLUMN description VARCHAR(280) NULL,
    ADD COLUMN invite_code VARCHAR(32)  NULL,
    ADD COLUMN avatar_path VARCHAR(255) NULL;

UPDATE chat_groups
SET invite_code = UPPER(SUBSTRING(REPLACE(UUID(), '-', ''), 1, 12))
WHERE invite_code IS NULL;

ALTER TABLE chat_groups
    MODIFY COLUMN invite_code VARCHAR(32) NOT NULL,
    ADD CONSTRAINT uq_chat_groups_invite_code UNIQUE (invite_code);

ALTER TABLE group_members
    ADD COLUMN role  ENUM('ADMIN', 'MEMBER') NOT NULL DEFAULT 'MEMBER',
    ADD COLUMN muted BOOLEAN                 NOT NULL DEFAULT FALSE;

UPDATE group_members gm
    JOIN chat_groups cg ON cg.id = gm.group_id
SET gm.role = 'ADMIN'
WHERE gm.user_id = cg.created_by;

CREATE TABLE IF NOT EXISTS pinned_messages (
    group_id   INT       NOT NULL,
    message_id BIGINT    NOT NULL,
    pinned_by  INT       NOT NULL,
    pinned_at  TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (group_id, message_id),
    INDEX idx_pinned_messages_group_at (group_id, pinned_at),
    CONSTRAINT fk_pin_group
        FOREIGN KEY (group_id) REFERENCES chat_groups (id) ON DELETE CASCADE,
    CONSTRAINT fk_pin_message
        FOREIGN KEY (message_id) REFERENCES messages (id) ON DELETE CASCADE,
    CONSTRAINT fk_pin_user
        FOREIGN KEY (pinned_by) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB;
