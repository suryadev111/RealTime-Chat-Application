package com.surya.chat.model;

import java.time.Instant;

/**
 * Represents a registered user account.
 */
public class User {
    private final int id;
    private final String username;
    private final String passwordHash;
    private final Instant createdAt;

    public User(int id, String username, String passwordHash, Instant createdAt) {
        this.id = id;
        this.username = username;
        this.passwordHash = passwordHash;
        this.createdAt = createdAt;
    }

    public int getId() {
        return id;
    }

    public String getUsername() {
        return username;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
