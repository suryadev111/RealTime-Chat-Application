-- ============================================================
-- V9 Backfill: v1 delivered=TRUE direct messages -> message_status
-- ============================================================

INSERT IGNORE INTO message_status (message_id, user_id, status)
SELECT id, receiver_id, 'DELIVERED'
FROM messages
WHERE receiver_id IS NOT NULL AND delivered = TRUE;
