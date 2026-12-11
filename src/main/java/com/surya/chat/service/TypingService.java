package com.surya.chat.service;

import com.surya.chat.dao.BlockDao;
import com.surya.chat.dao.GroupDao;
import com.surya.chat.dao.UserDao;
import com.surya.chat.model.Group;
import com.surya.chat.model.User;
import com.surya.chat.network.ClientHandler;
import com.surya.chat.network.SessionRegistry;
import com.surya.chat.protocol.Commands;
import com.surya.chat.protocol.ErrorCodes;
import com.surya.chat.protocol.JsonCodec;

import java.sql.SQLException;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Ephemeral typing indicator coordinator: throttles {@code typing=true} per connection/conversation
 * (1 per 2s), auto-clears after 6s of inactivity, and clears on disconnect.
 */
public class TypingService implements AutoCloseable {

    private static final long THROTTLE_MILLIS = 2_000L;
    private static final long AUTO_STOP_SECONDS = 6L;

    private final UserDao userDao;
    private final GroupDao groupDao;
    private final SessionRegistry sessionRegistry;
    private final Clock clock;
    private final ScheduledExecutorService scheduler;

    private final Map<ClientHandler, Map<String, TypingState>> activeByConnection = new ConcurrentHashMap<>();
    private BlockDao blockDao;

    private static final class TypingState {
        long lastTrueMillis;
        boolean currentlyTyping;
        ScheduledFuture<?> autoStopTask;
    }

    public TypingService(UserDao userDao, GroupDao groupDao, SessionRegistry sessionRegistry, Clock clock) {
        this.userDao = userDao;
        this.groupDao = groupDao;
        this.sessionRegistry = sessionRegistry;
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "typing-auto-stop");
            t.setDaemon(true);
            return t;
        });
    }

    public void setBlockDao(BlockDao blockDao) {
        this.blockDao = blockDao;
    }

    public void handleTyping(ClientHandler handler, User user, String conversation, boolean typing) throws SQLException {
        if (handler == null || user == null || conversation == null) {
            return;
        }
        // Validate target conversation exists and user has access
        if (conversation.startsWith(Commands.CONV_USER_PREFIX)) {
            String other = conversation.substring(Commands.CONV_USER_PREFIX.length());
            if (userDao.findByUsername(other).isEmpty()) {
                throw new ServiceException(ErrorCodes.NOT_FOUND, "User not found: " + other);
            }
        } else if (conversation.startsWith(Commands.CONV_GROUP_PREFIX)) {
            String groupName = conversation.substring(Commands.CONV_GROUP_PREFIX.length());
            Group group = groupDao.findByName(groupName)
                    .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Group not found: " + groupName));
            if (!groupDao.isMember(group.getId(), user.getId())) {
                throw new ServiceException(ErrorCodes.NOT_A_MEMBER, "You are not a member of group: " + groupName);
            }
        } else {
            throw new ServiceException(ErrorCodes.BAD_REQUEST, "Invalid conversation: " + conversation);
        }

        Map<String, TypingState> convMap = activeByConnection.computeIfAbsent(handler, k -> new ConcurrentHashMap<>());
        TypingState state = convMap.computeIfAbsent(conversation, k -> new TypingState());

        long now = clock.millis();
        synchronized (state) {
            if (typing) {
                if (now - state.lastTrueMillis < THROTTLE_MILLIS && state.currentlyTyping) {
                    return; // Drop extra typing=true silently
                }
                state.lastTrueMillis = now;
                state.currentlyTyping = true;
                if (state.autoStopTask != null) {
                    state.autoStopTask.cancel(false);
                }
                state.autoStopTask = scheduler.schedule(() -> autoStop(handler, user, conversation, state),
                        AUTO_STOP_SECONDS, TimeUnit.SECONDS);
            } else {
                boolean wasTyping = state.currentlyTyping;
                state.currentlyTyping = false;
                if (state.autoStopTask != null) {
                    state.autoStopTask.cancel(false);
                    state.autoStopTask = null;
                }
                if (!wasTyping) {
                    return;
                }
            }
        }

        broadcastTyping(user, conversation, typing);
    }

    public void clearTypingForConnection(ClientHandler handler, User user) {
        if (handler == null || user == null) {
            return;
        }
        Map<String, TypingState> convMap = activeByConnection.remove(handler);
        if (convMap == null || convMap.isEmpty()) {
            return;
        }
        for (Map.Entry<String, TypingState> entry : convMap.entrySet()) {
            TypingState state = entry.getValue();
            boolean wasTyping;
            synchronized (state) {
                wasTyping = state.currentlyTyping;
                state.currentlyTyping = false;
                if (state.autoStopTask != null) {
                    state.autoStopTask.cancel(false);
                    state.autoStopTask = null;
                }
            }
            if (wasTyping) {
                try {
                    broadcastTyping(user, entry.getKey(), false);
                } catch (SQLException ignored) {
                }
            }
        }
    }

    private void autoStop(ClientHandler handler, User user, String conversation, TypingState state) {
        synchronized (state) {
            if (!state.currentlyTyping) {
                return;
            }
            state.currentlyTyping = false;
            state.autoStopTask = null;
        }
        try {
            broadcastTyping(user, conversation, false);
        } catch (SQLException ignored) {
        }
    }

    private void broadcastTyping(User sender, String conversation, boolean typing) throws SQLException {
        if (conversation.startsWith(Commands.CONV_USER_PREFIX)) {
            String recipient = conversation.substring(Commands.CONV_USER_PREFIX.length());
            if (recipient.equals(sender.getUsername())) {
                return;
            }
            if (blockDao != null) {
                Optional<User> recUser = userDao.findByUsername(recipient);
                if (recUser.isPresent() && blockDao.isBlockedEitherWay(sender.getId(), recUser.get().getId())) {
                    return;
                }
            }
            Optional<ClientHandler> target = sessionRegistry.get(recipient);
            if (target.isPresent()) {
                String event = JsonCodec.eventTyping(Commands.CONV_USER_PREFIX + sender.getUsername(), sender.getUsername(), typing);
                target.get().send(event);
            }
        } else if (conversation.startsWith(Commands.CONV_GROUP_PREFIX)) {
            String groupName = conversation.substring(Commands.CONV_GROUP_PREFIX.length());
            Optional<Group> group = groupDao.findByName(groupName);
            if (group.isEmpty()) {
                return;
            }
            String event = JsonCodec.eventTyping(conversation, sender.getUsername(), typing);
            for (String member : groupDao.findMemberUsernames(group.get().getId())) {
                if (member.equals(sender.getUsername())) {
                    continue;
                }
                sessionRegistry.get(member).ifPresent(h -> h.send(event));
            }
        }
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
        activeByConnection.clear();
    }
}
