-- ============================================================
-- V1 Baseline: Real-Time Chat Application 1.0 schema
-- ============================================================

CREATE TABLE IF NOT EXISTS users (
    id            INT AUTO_INCREMENT PRIMARY KEY,
    username      VARCHAR(50)  NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    created_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_users_username UNIQUE (username)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS chat_groups (
    id         INT AUTO_INCREMENT PRIMARY KEY,
    name       VARCHAR(50) NOT NULL,
    created_by INT         NOT NULL,
    created_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_chat_groups_name UNIQUE (name),
    CONSTRAINT fk_chat_groups_creator
        FOREIGN KEY (created_by) REFERENCES users (id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS group_members (
    group_id  INT       NOT NULL,
    user_id   INT       NOT NULL,
    joined_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (group_id, user_id),
    CONSTRAINT fk_gm_group
        FOREIGN KEY (group_id) REFERENCES chat_groups (id) ON DELETE CASCADE,
    CONSTRAINT fk_gm_user
        FOREIGN KEY (user_id)  REFERENCES users (id)       ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS messages (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    sender_id   INT       NOT NULL,
    receiver_id INT       NULL,
    group_id    INT       NULL,
    content     TEXT      NOT NULL,
    sent_at     TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    delivered   BOOLEAN   NOT NULL DEFAULT FALSE,
    CONSTRAINT fk_msg_sender
        FOREIGN KEY (sender_id)   REFERENCES users (id),
    CONSTRAINT fk_msg_receiver
        FOREIGN KEY (receiver_id) REFERENCES users (id),
    CONSTRAINT fk_msg_group
        FOREIGN KEY (group_id)    REFERENCES chat_groups (id) ON DELETE CASCADE,
    CONSTRAINT chk_msg_target CHECK (
        (receiver_id IS NOT NULL AND group_id IS NULL) OR
        (receiver_id IS NULL     AND group_id IS NOT NULL)
    ),
    INDEX idx_msg_receiver_delivered (receiver_id, delivered),
    INDEX idx_msg_group_sent (group_id, sent_at),
    INDEX idx_msg_pair_sent (sender_id, receiver_id, sent_at)
) ENGINE=InnoDB;
