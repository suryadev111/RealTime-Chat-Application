package com.surya.chat.model;

import java.time.Instant;

/**
 * Stored file/image attachment metadata and public message-level summary.
 */
public record Attachment(
        String id,
        int uploaderId,
        String originalName,
        String storedName,
        String thumbStoredName,
        String mimeType,
        long sizeBytes,
        String sha256,
        boolean attached,
        Instant deletedAt,
        Instant createdAt
) {
    public Summary toSummary() {
        return new Summary(id, originalName, mimeType, sizeBytes, thumbStoredName != null && !thumbStoredName.isEmpty());
    }

    public record Summary(
            String id,
            String name,
            String mime,
            long size,
            boolean hasThumb
    ) {
    }
}
