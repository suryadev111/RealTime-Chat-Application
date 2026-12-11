package com.surya.chat.network;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe registry mapping authenticated usernames to their active {@link ClientHandler}.
 * This is the single place where shared live connection state resides.
 */
public class SessionRegistry {

    private final ConcurrentHashMap<String, ClientHandler> sessions = new ConcurrentHashMap<>();

    /**
     * Atomically registers a session if the username is not already logged in.
     *
     * @return {@code true} if registered, {@code false} if an active session already exists
     */
    public boolean register(String username, ClientHandler handler) {
        return sessions.putIfAbsent(username, handler) == null;
    }

    /**
     * Atomically replaces any existing session for {@code username} with {@code newHandler},
     * returning the previous handler or {@code null}.
     */
    public ClientHandler replace(String username, ClientHandler newHandler) {
        return sessions.put(username, newHandler);
    }

    /**
     * Removes the session only if it still maps to the given handler instance.
     */
    public boolean unregister(String username, ClientHandler handler) {
        if (username == null || handler == null) {
            return false;
        }
        return sessions.remove(username, handler);
    }

    public Optional<ClientHandler> get(String username) {
        return Optional.ofNullable(sessions.get(username));
    }

    public List<String> getOnlineUsernames() {
        List<String> users = new ArrayList<>(sessions.keySet());
        Collections.sort(users);
        return users;
    }

    public List<ClientHandler> getAllHandlers() {
        return List.copyOf(sessions.values());
    }

    public int size() {
        return sessions.size();
    }
}
