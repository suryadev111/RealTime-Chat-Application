package com.surya.chat.service;

import com.surya.chat.dao.UserDao;
import com.surya.chat.network.ClientHandler;
import com.surya.chat.network.SessionRegistry;
import com.surya.chat.protocol.Commands;

import java.sql.SQLException;
import java.util.List;

/**
 * Broadcasts online/offline presence updates and builds online/registered user lists.
 */
public class PresenceService {

    private final SessionRegistry sessionRegistry;
    private final UserDao userDao;

    public PresenceService(SessionRegistry sessionRegistry, UserDao userDao) {
        this.sessionRegistry = sessionRegistry;
        this.userDao = userDao;
    }

    public void broadcastOnline(String username) {
        broadcastStatus(username, Commands.ONLINE);
    }

    public void broadcastOffline(String username) {
        broadcastStatus(username, Commands.OFFLINE);
    }

    public String buildOnlineUsersResponse() {
        List<String> online = sessionRegistry.getOnlineUsernames();
        return Commands.USERS + Commands.DELIMITER + String.join(",", online);
    }

    public String buildAllUsersResponse(int currentUserId) throws SQLException {
        List<String> all = userDao.findAllUsernamesExcept(currentUserId);
        return Commands.ALL_USERS + Commands.DELIMITER + String.join(",", all);
    }

    private void broadcastStatus(String username, String status) {
        String payload = Commands.STATUS + Commands.DELIMITER + username + Commands.DELIMITER + status;
        for (ClientHandler handler : sessionRegistry.getAllHandlers()) {
            if (!username.equals(handler.getUsername())) {
                handler.send(payload);
            }
        }
    }
}
