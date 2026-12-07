package com.surya.chat.client.service;

import com.surya.chat.client.model.ChatMessage;
import com.surya.chat.client.model.Conversation;
import com.surya.chat.client.model.Conversation.Type;
import com.surya.chat.client.model.SessionState;
import com.surya.chat.client.net.ClientConnection;
import com.surya.chat.client.net.ServerMessage;
import com.surya.chat.client.net.ServerMessageParser;
import com.surya.chat.client.service.AuthService.AuthResult;
import com.surya.chat.client.util.TimeFormat;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Coordinates live messaging, history loading, groups, presence updates,
 * automatic reconnect with exponential backoff, and logout.
 */
public class ChatService {

    public record ActionResult(boolean success, String message) {
        public static ActionResult ok(String message) {
            return new ActionResult(true, message);
        }

        public static ActionResult fail(String message) {
            return new ActionResult(false, message);
        }
    }

    private enum RequestKind {
        SEND_MESSAGE,
        HISTORY,
        GROUP_CREATE,
        GROUP_JOIN,
        GROUP_LEAVE
    }

    private static final class PendingRequest {
        final RequestKind kind;
        final Conversation historyTarget;
        final List<ChatMessage> historyBuffer;
        final String groupName;
        final CompletableFuture<ActionResult> future;

        PendingRequest(RequestKind kind, Conversation historyTarget, String groupName, CompletableFuture<ActionResult> future) {
            this.kind = kind;
            this.historyTarget = historyTarget;
            this.historyBuffer = kind == RequestKind.HISTORY ? new ArrayList<>() : null;
            this.groupName = groupName;
            this.future = future;
        }
    }

    private final SessionState sessionState;
    private final AuthService authService;
    private final ExecutorService sendExecutor;
    private final ScheduledExecutorService reconnectScheduler;
    private final long backoffUnitMs;

    private final Consumer<String> onErrorNotice;
    private final Consumer<String> onDisconnected;
    private final Consumer<String> onReconnecting;
    private final Runnable onReconnected;
    private final Consumer<String> onReconnectFailedToLogin;
    private volatile Runnable onMessageNotification;

    private final Queue<PendingRequest> pendingRequests = new ConcurrentLinkedQueue<>();
    private final Queue<Conversation> historyQueue = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean manualStop = new AtomicBoolean(false);
    private final AtomicBoolean serviceConnected = new AtomicBoolean(true);
    private final AtomicBoolean attemptInProgress = new AtomicBoolean(false);
    private final AtomicInteger reconnectAttempt = new AtomicInteger(0);
    private final AtomicInteger duplicateLoginRetries = new AtomicInteger(0);

    private volatile ClientConnection connection;
    private volatile PendingRequest activeHistoryRequest;
    private volatile ScheduledFuture<?> scheduledReconnect;

    public ChatService(
            SessionState sessionState,
            ClientConnection connection,
            Consumer<String> onErrorNotice,
            Consumer<String> onDisconnected) {
        this(sessionState, connection, new AuthService(), 1000L, onErrorNotice, onDisconnected, null, null, null);
    }

    public ChatService(
            SessionState sessionState,
            ClientConnection connection,
            AuthService authService,
            long backoffUnitMs,
            Consumer<String> onErrorNotice,
            Consumer<String> onDisconnected,
            Consumer<String> onReconnecting,
            Runnable onReconnected,
            Consumer<String> onReconnectFailedToLogin) {
        this.sessionState = Objects.requireNonNull(sessionState, "sessionState must not be null");
        this.connection = Objects.requireNonNull(connection, "connection must not be null");
        this.authService = Objects.requireNonNull(authService, "authService must not be null");
        this.backoffUnitMs = backoffUnitMs;
        this.onErrorNotice = onErrorNotice;
        this.onDisconnected = onDisconnected;
        this.onReconnecting = onReconnecting;
        this.onReconnected = onReconnected;
        this.onReconnectFailedToLogin = onReconnectFailedToLogin;

        this.sendExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "chat-client-sender");
            t.setDaemon(true);
            return t;
        });
        this.reconnectScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "chat-client-reconnect");
            t.setDaemon(true);
            return t;
        });
    }

    public void setOnMessageNotification(Runnable onMessageNotification) {
        this.onMessageNotification = onMessageNotification;
    }

    public ClientConnection getConnection() {
        return connection;
    }

    public void requestOnlineUsers() {
        sendAsync("USERS");
    }

    public void requestAllUsers() {
        sendAsync("ALL_USERS");
    }

    public void requestGroups() {
        sendAsync("GROUPS");
    }

    public synchronized void requestHistoryIfNeeded(Conversation conversation, int limit) {
        if (conversation == null || conversation.isHistoryLoaded()) {
            return;
        }
        if (activeHistoryRequest != null && conversation.equals(activeHistoryRequest.historyTarget)) {
            return;
        }
        if (activeHistoryRequest == null) {
            PendingRequest req = new PendingRequest(RequestKind.HISTORY, conversation, null, null);
            activeHistoryRequest = req;
            pendingRequests.add(req);
            sendAsync("HISTORY|" + conversation.getId() + "|" + limit);
        } else if (!historyQueue.contains(conversation)) {
            historyQueue.add(conversation);
        }
    }

    private synchronized void dispatchNextQueuedHistory() {
        if (activeHistoryRequest != null || manualStop.get() || !serviceConnected.get()) {
            return;
        }
        Conversation next;
        while ((next = historyQueue.poll()) != null) {
            if (!next.isHistoryLoaded()) {
                PendingRequest req = new PendingRequest(RequestKind.HISTORY, next, null, null);
                activeHistoryRequest = req;
                pendingRequests.add(req);
                sendAsync("HISTORY|" + next.getId() + "|50");
                return;
            }
        }
    }

    public void sendDirectMessage(String toUser, String text) {
        if (toUser == null || toUser.isBlank() || text == null || text.isBlank() || !sessionState.isConnected()) {
            return;
        }
        String trimmed = text.trim();
        pendingRequests.add(new PendingRequest(RequestKind.SEND_MESSAGE, null, null, null));
        sendAsync("MSG|" + toUser + "|" + escapeText(trimmed));

        runOnFx(() -> {
            Conversation conv = getOrCreateDirectConversation(toUser, false);
            appendMessageWithSeparator(conv, ChatMessage.of(sessionState.getCurrentUsername(), trimmed, Instant.now(), false));
            sortConversations(sessionState.getDirectConversations());
        });
    }

    public void sendGroupMessage(String groupName, String text) {
        if (groupName == null || groupName.isBlank() || text == null || text.isBlank() || !sessionState.isConnected()) {
            return;
        }
        String trimmed = text.trim();
        pendingRequests.add(new PendingRequest(RequestKind.SEND_MESSAGE, null, groupName, null));
        sendAsync("GROUP_MSG|" + groupName + "|" + escapeText(trimmed));

        runOnFx(() -> {
            Conversation conv = getOrCreateGroupConversation(groupName);
            appendMessageWithSeparator(conv, ChatMessage.groupOf(sessionState.getCurrentUsername(), trimmed, Instant.now(), false));
            sortConversations(sessionState.getGroupConversations());
        });
    }

    public CompletableFuture<ActionResult> createGroup(String groupName) {
        return sendGroupAction(RequestKind.GROUP_CREATE, "GROUP_CREATE|" + groupName, groupName);
    }

    public CompletableFuture<ActionResult> joinGroup(String groupName) {
        return sendGroupAction(RequestKind.GROUP_JOIN, "GROUP_JOIN|" + groupName, groupName);
    }

    public CompletableFuture<ActionResult> leaveGroup(String groupName) {
        return sendGroupAction(RequestKind.GROUP_LEAVE, "GROUP_LEAVE|" + groupName, groupName);
    }

    private CompletableFuture<ActionResult> sendGroupAction(RequestKind kind, String wireCommand, String groupName) {
        if (groupName == null || groupName.isBlank()) {
            return CompletableFuture.completedFuture(ActionResult.fail("Group name is required"));
        }
        if (groupName.contains("|") || groupName.contains(",") || groupName.chars().anyMatch(Character::isWhitespace)) {
            return CompletableFuture.completedFuture(ActionResult.fail("Group name cannot contain spaces, '|', or ','"));
        }
        CompletableFuture<ActionResult> future = new CompletableFuture<>();
        pendingRequests.add(new PendingRequest(kind, null, groupName, future));
        sendAsync(wireCommand);
        return future;
    }

    /**
     * Handles an incoming raw line from {@link ClientConnection}'s reader thread.
     */
    public void handleServerLine(String rawLine) {
        ServerMessage message;
        try {
            message = ServerMessageParser.parse(rawLine);
        } catch (IllegalArgumentException e) {
            return;
        }

        if (message instanceof ServerMessage.DirectMessage dm) {
            runOnFx(() -> {
                Conversation conv = getOrCreateDirectConversation(dm.fromUser(), true);
                appendMessageWithSeparator(conv, ChatMessage.of(dm.fromUser(), dm.text(), dm.timestamp(), true));
                if (!conv.equals(sessionState.getSelectedConversation())) {
                    conv.setUnreadCount(conv.getUnreadCount() + 1);
                }
                sortConversations(sessionState.getDirectConversations());
                if (onMessageNotification != null) {
                    onMessageNotification.run();
                }
            });
        } else if (message instanceof ServerMessage.GroupMessage gm) {
            runOnFx(() -> {
                Conversation conv = getOrCreateGroupConversation(gm.group());
                boolean incoming = !gm.fromUser().equals(sessionState.getCurrentUsername());
                appendMessageWithSeparator(conv, ChatMessage.groupOf(gm.fromUser(), gm.text(), gm.timestamp(), incoming));
                if (!conv.equals(sessionState.getSelectedConversation())) {
                    conv.setUnreadCount(conv.getUnreadCount() + 1);
                }
                sortConversations(sessionState.getGroupConversations());
                if (incoming && onMessageNotification != null) {
                    onMessageNotification.run();
                }
            });
        } else if (message instanceof ServerMessage.History hist) {
            PendingRequest pending = activeHistoryRequest;
            if (pending == null || pending.historyBuffer == null) {
                return;
            }
            boolean incoming = !hist.sender().equals(sessionState.getCurrentUsername());
            ChatMessage item = pending.historyTarget.getType() == Type.GROUP
                    ? ChatMessage.groupHistoryOf(hist.sender(), hist.text(), hist.timestamp(), incoming)
                    : ChatMessage.ofHistory(hist.sender(), hist.text(), hist.timestamp(), incoming);
            pending.historyBuffer.add(item);
        } else if (message instanceof ServerMessage.Ok ok) {
            handleOk(ok);
        } else if (message instanceof ServerMessage.Error err) {
            handleError(err);
        } else if (message instanceof ServerMessage.Status status) {
            runOnFx(() -> {
                if (status.online()) {
                    sessionState.getOnlineUsers().add(status.username());
                } else {
                    sessionState.getOnlineUsers().remove(status.username());
                }
                if (!status.username().equals(sessionState.getCurrentUsername())) {
                    Optional<Conversation> existing = findDirectConversation(status.username());
                    if (existing.isPresent()) {
                        existing.get().setOnline(status.online());
                    } else if (status.online()) {
                        getOrCreateDirectConversation(status.username(), true);
                    }
                }
            });
        } else if (message instanceof ServerMessage.Users users) {
            runOnFx(() -> applyOnlineUsers(users.usernames()));
        } else if (message instanceof ServerMessage.AllUsers allUsers) {
            runOnFx(() -> applyAllUsers(allUsers.usernames()));
        } else if (message instanceof ServerMessage.Groups groups) {
            runOnFx(() -> applyUserGroups(groups.groups()));
        }
    }

    private void handleOk(ServerMessage.Ok ok) {
        PendingRequest req = pendingRequests.poll();
        if (req == null) {
            return;
        }
        switch (req.kind) {
            case HISTORY -> {
                if (req == activeHistoryRequest) {
                    activeHistoryRequest = null;
                }
                List<ChatMessage> loaded = List.copyOf(req.historyBuffer);
                runOnFx(() -> {
                    mergeHistoryIntoConversation(req.historyTarget, loaded);
                    sortConversations(req.historyTarget.getType() == Type.DIRECT
                            ? sessionState.getDirectConversations()
                            : sessionState.getGroupConversations());
                });
                dispatchNextQueuedHistory();
            }
            case GROUP_CREATE, GROUP_JOIN -> runOnFx(() -> {
                Conversation conv = getOrCreateGroupConversation(req.groupName);
                if (req.kind == RequestKind.GROUP_JOIN) {
                    conv.getMessages().clear();
                    conv.setUnreadCount(0);
                    conv.setHistoryLoaded(false);
                } else {
                    conv.setHistoryLoaded(true);
                }
                sessionState.setSelectedConversation(conv);
                if (req.future != null) {
                    req.future.complete(ActionResult.ok(ok.message()));
                }
            });
            case GROUP_LEAVE -> runOnFx(() -> {
                sessionState.getGroupConversations().stream()
                        .filter(c -> c.getId().equals(req.groupName))
                        .forEach(c -> {
                            c.getMessages().clear();
                            c.setUnreadCount(0);
                            c.setHistoryLoaded(false);
                        });
                sessionState.getGroupConversations().removeIf(c -> c.getId().equals(req.groupName));
                Conversation selected = sessionState.getSelectedConversation();
                if (selected != null && selected.getType() == Type.GROUP && selected.getId().equals(req.groupName)) {
                    sessionState.setSelectedConversation(null);
                }
                if (req.future != null) {
                    req.future.complete(ActionResult.ok(ok.message()));
                }
            });
            case SEND_MESSAGE -> {
                // Confirmed by server
            }
        }
    }

    private void handleError(ServerMessage.Error err) {
        PendingRequest req = pendingRequests.poll();
        if (req != null) {
            if (req.kind == RequestKind.HISTORY && req == activeHistoryRequest) {
                activeHistoryRequest = null;
                req.historyTarget.setHistoryLoaded(true);
                dispatchNextQueuedHistory();
            }
            if (req.future != null) {
                runOnFx(() -> req.future.complete(ActionResult.fail(err.reason())));
                return;
            }
        }
        runOnFx(() -> {
            if (onErrorNotice != null) {
                onErrorNotice.accept(err.reason());
            }
        });
    }

    public void handleDisconnect(String reason) {
        while (!pendingRequests.isEmpty()) {
            PendingRequest req = pendingRequests.poll();
            if (req != null && req.future != null) {
                req.future.complete(ActionResult.fail("Disconnected: " + reason));
            }
        }
        activeHistoryRequest = null;
        serviceConnected.set(false);

        runOnFx(() -> {
            sessionState.setConnected(false);
            if (onDisconnected != null) {
                onDisconnected.accept(reason);
            }
        });

        if (!manualStop.get() && !sessionState.getCurrentPassword().isEmpty()) {
            scheduleNextReconnect();
        }
    }

    /**
     * Triggers an immediate reconnect attempt (e.g. from the banner's Reconnect button).
     */
    public void triggerReconnectNow() {
        if (manualStop.get() || serviceConnected.get()) {
            return;
        }
        ScheduledFuture<?> pending = scheduledReconnect;
        if (pending != null) {
            pending.cancel(false);
        }
        reconnectScheduler.execute(this::attemptReconnect);
    }

    private void scheduleNextReconnect() {
        if (manualStop.get() || serviceConnected.get()) {
            return;
        }
        int attempt = reconnectAttempt.incrementAndGet();
        int delaySec = ReconnectBackoff.delaySecondsForAttempt(attempt);
        long delayMs = delaySec * backoffUnitMs;
        scheduledReconnect = reconnectScheduler.schedule(this::attemptReconnect, delayMs, TimeUnit.MILLISECONDS);
    }

    private void attemptReconnect() {
        if (manualStop.get() || serviceConnected.get() || !attemptInProgress.compareAndSet(false, true)) {
            return;
        }
        try {
            runOnFx(() -> {
                if (onReconnecting != null) {
                    onReconnecting.accept("Reconnecting...");
                }
            });

            String host = sessionState.getServerHost();
            int port = sessionState.getServerPort();
            String username = sessionState.getCurrentUsername();
            String password = sessionState.getCurrentPassword();

            if (username == null || username.isBlank() || password == null || password.isEmpty()) {
                return;
            }

            AuthResult result = authService.authenticate(
                    host,
                    port,
                    username,
                    password,
                    false,
                    this::handleServerLine,
                    this::handleDisconnect
            );

            if (manualStop.get()) {
                if (result.connection() != null) {
                    result.connection().close();
                }
                return;
            }

            if (result.success()) {
                this.connection = result.connection();
                serviceConnected.set(true);
                reconnectAttempt.set(0);
                duplicateLoginRetries.set(0);

                runOnFx(() -> {
                    sessionState.setConnected(true);
                    if (onReconnected != null) {
                        onReconnected.run();
                    }
                    Conversation selected = sessionState.getSelectedConversation();
                    if (selected != null) {
                        selected.setHistoryLoaded(false);
                        requestHistoryIfNeeded(selected, 50);
                    }
                });
                requestOnlineUsers();
                requestAllUsers();
                requestGroups();
            } else {
                String err = result.errorMessage() != null ? result.errorMessage() : "Disconnected";
                if (err.toLowerCase().contains("already logged in")) {
                    int dupCount = duplicateLoginRetries.incrementAndGet();
                    if (dupCount >= ReconnectBackoff.MAX_DUPLICATE_LOGIN_RETRIES) {
                        manualStop.set(true);
                        runOnFx(() -> {
                            sessionState.clearCredentials();
                            sessionState.setConnected(false);
                            if (onReconnectFailedToLogin != null) {
                                onReconnectFailedToLogin.accept("Previous session is still active on the server. Please log in again.");
                            }
                        });
                        return;
                    }
                }
                runOnFx(() -> {
                    if (onDisconnected != null) {
                        onDisconnected.accept(err);
                    }
                });
                scheduleNextReconnect();
            }
        } finally {
            attemptInProgress.set(false);
        }
    }

    public Conversation openDirectConversation(String username) {
        boolean online = sessionState.getOnlineUsers().contains(username);
        Conversation conv = getOrCreateDirectConversation(username, online);
        conv.setUnreadCount(0);
        sessionState.setSelectedConversation(conv);
        return conv;
    }

    public void logout(Runnable afterLogout) {
        manualStop.set(true);
        ScheduledFuture<?> pending = scheduledReconnect;
        if (pending != null) {
            pending.cancel(true);
        }
        reconnectScheduler.shutdownNow();

        sendExecutor.submit(() -> {
            try {
                if (connection != null && connection.isConnected()) {
                    connection.send("LOGOUT");
                }
            } catch (Exception ignored) {
            } finally {
                if (connection != null) {
                    connection.close();
                }
                sendExecutor.shutdownNow();
                runOnFx(() -> {
                    sessionState.setConnected(false);
                    sessionState.setSelectedConversation(null);
                    sessionState.clearCredentials();
                    sessionState.getDirectConversations().clear();
                    sessionState.getGroupConversations().clear();
                    sessionState.getOnlineUsers().clear();
                    if (afterLogout != null) {
                        afterLogout.run();
                    }
                });
            }
        });
    }

    public void shutdown() {
        manualStop.set(true);
        ScheduledFuture<?> pending = scheduledReconnect;
        if (pending != null) {
            pending.cancel(true);
        }
        reconnectScheduler.shutdownNow();
        sendExecutor.shutdownNow();
        if (connection != null) {
            connection.close();
        }
        sessionState.clearCredentials();
    }

    private void sendAsync(String line) {
        if (manualStop.get()) {
            return;
        }
        sendExecutor.submit(() -> {
            try {
                ClientConnection conn = this.connection;
                if (conn != null && conn.isConnected()) {
                    conn.send(line);
                }
            } catch (Exception e) {
                runOnFx(() -> {
                    if (onErrorNotice != null) {
                        onErrorNotice.accept("Failed to send: " + e.getMessage());
                    }
                });
            }
        });
    }

    private void applyOnlineUsers(List<String> usernames) {
        sessionState.getOnlineUsers().clear();
        sessionState.getOnlineUsers().addAll(usernames);

        for (Conversation conv : sessionState.getDirectConversations()) {
            conv.setOnline(sessionState.getOnlineUsers().contains(conv.getId()));
        }
        for (String user : usernames) {
            if (!user.equals(sessionState.getCurrentUsername())) {
                getOrCreateDirectConversation(user, true);
            }
        }
    }

    private void applyAllUsers(List<String> usernames) {
        for (String user : usernames) {
            if (!user.equals(sessionState.getCurrentUsername())) {
                boolean online = sessionState.getOnlineUsers().contains(user);
                Conversation conv = getOrCreateDirectConversation(user, online);
                requestHistoryIfNeeded(conv, 50);
            }
        }
    }

    private void applyUserGroups(List<String> groups) {
        for (String groupName : groups) {
            Conversation conv = getOrCreateGroupConversation(groupName);
            requestHistoryIfNeeded(conv, 50);
        }
    }

    private Conversation getOrCreateDirectConversation(String username, boolean online) {
        Optional<Conversation> existing = findDirectConversation(username);
        if (existing.isPresent()) {
            Conversation conv = existing.get();
            if (online) {
                conv.setOnline(true);
            }
            return conv;
        }
        Conversation created = new Conversation(username, Type.DIRECT, online, 0);
        sessionState.getDirectConversations().add(created);
        return created;
    }

    private Conversation getOrCreateGroupConversation(String groupName) {
        return sessionState.getGroupConversations().stream()
                .filter(c -> c.getId().equals(groupName))
                .findFirst()
                .orElseGet(() -> {
                    Conversation created = new Conversation(groupName, Type.GROUP, false, 0);
                    sessionState.getGroupConversations().add(created);
                    return created;
                });
    }

    private Optional<Conversation> findDirectConversation(String username) {
        return sessionState.getDirectConversations().stream()
                .filter(c -> c.getId().equals(username))
                .findFirst();
    }

    private static void mergeHistoryIntoConversation(Conversation conv, List<ChatMessage> historyItems) {
        conv.setHistoryLoaded(true);
        if (historyItems.isEmpty()) {
            return;
        }

        List<ChatMessage> existingNonSeparators = conv.getMessages().stream()
                .filter(m -> !m.daySeparator())
                .toList();

        Set<String> seenKeys = new HashSet<>();
        List<ChatMessage> merged = new ArrayList<>(historyItems.size() + existingNonSeparators.size());

        for (ChatMessage msg : historyItems) {
            String key = dedupKey(msg);
            if (seenKeys.add(key)) {
                merged.add(msg);
            }
        }
        for (ChatMessage msg : existingNonSeparators) {
            String key = dedupKey(msg);
            if (seenKeys.add(key)) {
                merged.add(msg);
            }
        }

        conv.getMessages().setAll(withDaySeparators(merged));
    }

    private static List<ChatMessage> withDaySeparators(List<ChatMessage> messages) {
        List<ChatMessage> result = new ArrayList<>(messages.size() + 2);
        LocalDate lastDate = null;
        for (ChatMessage msg : messages) {
            LocalDate msgDate = TimeFormat.toLocalDate(msg.timestamp());
            if (!msgDate.equals(lastDate)) {
                result.add(ChatMessage.separator(TimeFormat.formatDayLabel(msg.timestamp())));
                lastDate = msgDate;
            }
            result.add(msg);
        }
        return result;
    }

    private static void appendMessageWithSeparator(Conversation conv, ChatMessage msg) {
        LocalDate msgDate = TimeFormat.toLocalDate(msg.timestamp());
        LocalDate lastDate = null;
        for (int i = conv.getMessages().size() - 1; i >= 0; i--) {
            ChatMessage existing = conv.getMessages().get(i);
            if (!existing.daySeparator()) {
                lastDate = TimeFormat.toLocalDate(existing.timestamp());
                break;
            }
        }
        if (!msgDate.equals(lastDate)) {
            conv.getMessages().add(ChatMessage.separator(TimeFormat.formatDayLabel(msg.timestamp())));
        }
        conv.getMessages().add(msg);
    }

    private static String dedupKey(ChatMessage msg) {
        long epochSec = msg.timestamp() != null ? msg.timestamp().getEpochSecond() : 0L;
        return msg.sender() + "|" + msg.text() + "|" + epochSec;
    }

    private static String escapeText(String text) {
        return text
                .replace("\\", "\\\\")
                .replace("\r\n", "\\n")
                .replace("\n", "\\n")
                .replace("\r", "\\n");
    }

    private static final Comparator<Conversation> RECENT_FIRST_COMPARATOR = (a, b) -> {
        Instant ta = a.getLastMessageInstant();
        Instant tb = b.getLastMessageInstant();
        if (ta != null && tb != null) {
            int cmp = tb.compareTo(ta);
            if (cmp != 0) {
                return cmp;
            }
        } else if (ta != null) {
            return -1;
        } else if (tb != null) {
            return 1;
        }
        return a.getId().compareToIgnoreCase(b.getId());
    };

    private static void sortConversations(ObservableList<Conversation> list) {
        if (list.size() > 1) {
            FXCollections.sort(list, RECENT_FIRST_COMPARATOR);
        }
    }

    private static void runOnFx(Runnable action) {
        if (Platform.isFxApplicationThread()) {
            action.run();
        } else {
            Platform.runLater(action);
        }
    }
}
