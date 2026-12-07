-- ============================================================
-- Real-Time Chat Application - MySQL schema
-- Requires MySQL 8.0.16+ (CHECK constraints are enforced from there)
-- Run:  mysql -u root -p < sql/schema.sql
-- ============================================================

CREATE DATABASE IF NOT EXISTS chat_app
    CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

USE chat_app;

-- ------------------------------------------------------------
-- users
-- password_hash stores the BCrypt output (60 chars); never store plain text
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS users (
    id            INT AUTO_INCREMENT PRIMARY KEY,
    username      VARCHAR(50)  NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    created_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_users_username UNIQUE (username)
) ENGINE=InnoDB;

-- ------------------------------------------------------------
-- chat_groups
-- Named chat_groups, not groups: GROUPS is a reserved word in MySQL 8,
-- so a table called `groups` would need backticks in every query.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS chat_groups (
    id         INT AUTO_INCREMENT PRIMARY KEY,
    name       VARCHAR(50) NOT NULL,
    created_by INT         NOT NULL,
    created_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_chat_groups_name UNIQUE (name),
    CONSTRAINT fk_chat_groups_creator
        FOREIGN KEY (created_by) REFERENCES users (id)
) ENGINE=InnoDB;

-- ------------------------------------------------------------
-- group_members (many-to-many: users <-> chat_groups)
-- ------------------------------------------------------------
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

-- ------------------------------------------------------------
-- messages
-- One-on-one message: receiver_id is set, group_id is NULL
-- Group message:      group_id is set,    receiver_id is NULL
-- delivered applies to one-on-one messages (offline delivery)
-- ------------------------------------------------------------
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
    -- exactly one target: a user or a group, never both, never neither
    CONSTRAINT chk_msg_target CHECK (
        (receiver_id IS NOT NULL AND group_id IS NULL) OR
        (receiver_id IS NULL     AND group_id IS NOT NULL)
    ),
    -- offline delivery: "undelivered messages for this user"
    INDEX idx_msg_receiver_delivered (receiver_id, delivered),
    -- group history, newest first
    INDEX idx_msg_group_sent (group_id, sent_at),
    -- one-on-one history between two users
    INDEX idx_msg_pair_sent (sender_id, receiver_id, sent_at)
) ENGINE=InnoDB;
