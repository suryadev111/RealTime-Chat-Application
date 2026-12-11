-- ============================================================
-- V3 Sessions: device label and lookup index
-- ============================================================

ALTER TABLE sessions
    ADD COLUMN device_label VARCHAR(100) NULL,
    ADD INDEX idx_sessions_user_expires (user_id, expires_at);
