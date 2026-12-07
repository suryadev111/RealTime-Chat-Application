package com.surya.chat.model;

/**
 * Represents a chat group.
 */
public class Group {
    private final int id;
    private final String name;
    private final int createdBy;

    public Group(int id, String name, int createdBy) {
        this.id = id;
        this.name = name;
        this.createdBy = createdBy;
    }

    public int getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public int getCreatedBy() {
        return createdBy;
    }
}
