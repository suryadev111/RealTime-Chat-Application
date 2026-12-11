package com.surya.chat.service;

import com.surya.chat.dao.BlockDao;
import com.surya.chat.dao.UserDao;
import com.surya.chat.model.User;
import com.surya.chat.network.ClientHandler;
import com.surya.chat.network.SessionRegistry;
import com.surya.chat.protocol.JsonCodec;

import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Broadcasts online/offline presence events and queries online/registered user lists.
 */
public class PresenceService {

    private final SessionRegistry sessionRegistry;
    private final UserDao userDao;
    private BlockDao blockDao;

    public PresenceService(SessionRegistry sessionRegistry, UserDao userDao) {
        this.sessionRegistry = sessionRegistry;
        this.userDao = userDao;
    }

    public void setBlockDao(BlockDao blockDao) {
        this.blockDao = blockDao;
    }

    public void broadcastOnline(String username) {
        broadcastStatus(username, true);
    }

    public void broadcastOffline(String username) {
        broadcastStatus(username, false);
    }

    public void recordLastSeenNow(User user) {
        if (user == null) {
            return;
        }
        try {
            userDao.updateLastSeen(user.getId(), Instant.now());
        } catch (SQLException ignored) {
        }
    }

    public List<String> getOnlineUsers() {
        return sessionRegistry.getOnlineUsernames();
    }

    public List<String> getOnlineUsersFor(User caller) throws SQLException {
        List<String> online = sessionRegistry.getOnlineUsernames();
        if (blockDao == null || caller == null) {
            return online;
        }
        Set<String> blocked = blockDao.findBlockedEitherWayUsernames(caller.getId());
        if (blocked.isEmpty()) {
            return online;
        }
        return online.stream().filter(u -> !blocked.contains(u)).toList();
    }

    public List<String> getAllUsersExcept(int currentUserId) throws SQLException {
        return userDao.findAllUsernamesExcept(currentUserId);
    }

    public Map<String, Instant> getLastSeenMapFor(User caller, List<String> usernames) throws SQLException {
        Map<String, Instant> map = new LinkedHashMap<>();
        if (usernames == null || usernames.isEmpty()) {
            return map;
        }
        Set<String> blocked = (blockDao != null && caller != null)
                ? blockDao.findBlockedEitherWayUsernames(caller.getId())
                : Set.of();
        for (String name : usernames) {
            if (blocked.contains(name)) {
                map.put(name, null);
                continue;
            }
            userDao.findByUsername(name).ifPresent(u -> map.put(name, u.getLastSeenAt()));
        }
        return map;
    }

    private void broadcastStatus(String username, boolean online) {
        Set<String> blocked = Set.of();
        if (blockDao != null) {
            try {
                User u = userDao.findByUsername(username).orElse(null);
                if (u != null) {
                    blocked = blockDao.findBlockedEitherWayUsernames(u.getId());
                }
            } catch (SQLException ignored) {
            }
        }
        String payload = JsonCodec.eventStatus(username, online);
        for (ClientHandler handler : sessionRegistry.getAllHandlers()) {
            String target = handler.getUsername();
            if (!username.equals(target) && (target == null || !blocked.contains(target))) {
                handler.send(payload);
            }
        }
    }
}
