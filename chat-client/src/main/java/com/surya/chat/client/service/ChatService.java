package com.surya.chat.client.service;

import com.surya.chat.client.model.ChatMessage;
import com.surya.chat.client.model.Conversation;
import com.surya.chat.client.model.Conversation.Type;
import com.surya.chat.client.model.SessionState;
import com.surya.chat.client.net.ClientConnection;
import com.surya.chat.client.net.RequestTracker;
import com.surya.chat.client.net.ServerMessage;
import com.surya.chat.client.net.ServerMessage.GroupMemberItem;
import com.surya.chat.client.net.ServerMessage.GroupSummaryItem;
import com.surya.chat.client.net.ServerMessage.GroupUpdateEvent;
import com.surya.chat.client.net.ServerMessage.HistoryItem;
import com.surya.chat.client.net.ServerMessage.MessageDeletedEvent;
import com.surya.chat.client.net.ServerMessage.MessageEditedEvent;
import com.surya.chat.client.net.ServerMessage.MessageEvent;
import com.surya.chat.client.net.ServerMessage.ReactionEvent;
import com.surya.chat.client.net.ServerMessage.ReactionItem;
import com.surya.chat.client.net.ServerMessage.ReceiptEvent;
import com.surya.chat.client.net.ServerMessage.Reply;
import com.surya.chat.client.net.ServerMessage.ReplyPreview;
import com.surya.chat.client.net.ServerMessage.StatusEvent;
import com.surya.chat.client.net.ServerMessage.TypingEvent;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Coordinates Protocol v2 live messaging, history loading, groups, presence updates,
 * request-id matching with timeouts, automatic reconnect, and logout.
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

    private static final String USER_PREFIX = "user:";
    private static final String GROUP_PREFIX = "group:";

    private final SessionState sessionState;
    private final AuthService authService;
    private final RequestTracker requestTracker;
    private final ExecutorService sendExecutor;
    private final ScheduledExecutorService reconnectScheduler;
    private final long backoffUnitMs;
    private final long heartbeatIntervalMs;
    private final long heartbeatTimeoutMs;

    private final Consumer<String> onErrorNotice;
    private final Consumer<String> onDisconnected;
    private final Consumer<String> onReconnecting;
    private final Runnable onReconnected;
    private final Consumer<String> onReconnectFailedToLogin;
    private volatile Runnable onMessageNotification;

    private final AtomicBoolean manualStop = new AtomicBoolean(false);
    private final AtomicBoolean serviceConnected = new AtomicBoolean(true);
    private final AtomicBoolean attemptInProgress = new AtomicBoolean(false);
    private final AtomicInteger reconnectAttempt = new AtomicInteger(0);
    private final AtomicInteger duplicateLoginRetries = new AtomicInteger(0);

    private volatile ClientConnection connection;
    private volatile ScheduledFuture<?> scheduledReconnect;

    private final Set<Long> pendingDeliveredIds = new LinkedHashSet<>();
    private ScheduledFuture<?> deliveredFlushTask;
    private final Map<String, Long> lastTypingTrueMsByConv = new ConcurrentHashMap<>();
    private final Map<String, ScheduledFuture<?>> typingExpireTasks = new ConcurrentHashMap<>();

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
        this(sessionState, connection, authService, backoffUnitMs, 20_000L, 10_000L,
                onErrorNotice, onDisconnected, onReconnecting, onReconnected, onReconnectFailedToLogin);
    }

    public ChatService(
            SessionState sessionState,
            ClientConnection connection,
            AuthService authService,
            long backoffUnitMs,
            long heartbeatIntervalMs,
            long heartbeatTimeoutMs,
            Consumer<String> onErrorNotice,
            Consumer<String> onDisconnected,
            Consumer<String> onReconnecting,
            Runnable onReconnected,
            Consumer<String> onReconnectFailedToLogin) {
        this.sessionState = Objects.requireNonNull(sessionState, "sessionState must not be null");
        this.connection = Objects.requireNonNull(connection, "connection must not be null");
        this.authService = Objects.requireNonNull(authService, "authService must not be null");
        this.backoffUnitMs = backoffUnitMs;
        this.heartbeatIntervalMs = heartbeatIntervalMs;
        this.heartbeatTimeoutMs = heartbeatTimeoutMs;
        this.onErrorNotice = onErrorNotice;
        this.onDisconnected = onDisconnected;
        this.onReconnecting = onReconnecting;
        this.onReconnected = onReconnected;
        this.onReconnectFailedToLogin = onReconnectFailedToLogin;
        this.requestTracker = new RequestTracker(10_000L);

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
        if (this.heartbeatIntervalMs > 0) {
            this.reconnectScheduler.scheduleAtFixedRate(
                    this::sendHeartbeat,
                    this.heartbeatIntervalMs,
                    this.heartbeatIntervalMs,
                    TimeUnit.MILLISECONDS
            );
        }
    }

    public void setOnMessageNotification(Runnable onMessageNotification) {
        this.onMessageNotification = onMessageNotification;
    }

    public ClientConnection getConnection() {
        return connection;
    }

    public void requestOnlineUsers() {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildSimple(id, "USERS"));
        future.whenComplete((reply, err) -> {
            if (reply != null && reply.ok() && reply.users() != null) {
                Map<String, Instant> lastSeen = ServerMessageParser.extractLastSeenMap(reply);
                runOnFx(() -> {
                    applyOnlineUsers(reply.users());
                    applyLastSeen(lastSeen);
                });
            }
        });
    }

    public void requestAllUsers() {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildSimple(id, "ALL_USERS"));
        future.whenComplete((reply, err) -> {
            if (reply != null && reply.ok() && reply.users() != null) {
                Map<String, Instant> lastSeen = ServerMessageParser.extractLastSeenMap(reply);
                runOnFx(() -> {
                    applyAllUsers(reply.users());
                    applyLastSeen(lastSeen);
                });
            }
        });
    }

    private void applyLastSeen(Map<String, Instant> lastSeen) {
        if (lastSeen == null || lastSeen.isEmpty()) {
            return;
        }
        for (Conversation conv : sessionState.getDirectConversations()) {
            if (conv.isOnline()) {
                conv.setLastSeenText("");
            } else {
                Instant ts = lastSeen.get(conv.getId());
                conv.setLastSeenText(ts != null ? "last seen " + TimeFormat.formatMessageTime(ts) : "");
            }
        }
    }

    public void requestGroups() {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildSimple(id, "GROUPS"));
        future.whenComplete((reply, err) -> {
            if (reply != null && reply.ok()) {
                if (reply.groupDetails() != null) {
                    runOnFx(() -> applyGroupSummaries(reply.groupDetails()));
                } else if (reply.groups() != null) {
                    runOnFx(() -> applyUserGroups(reply.groups()));
                }
            }
        });
    }

    public void retryHistory(Conversation conversation, int limit) {
        if (conversation == null) {
            return;
        }
        conversation.setHistoryLoaded(false);
        conversation.setHistoryError("");
        requestHistoryIfNeeded(conversation, limit);
    }

    public void requestHistoryIfNeeded(Conversation conversation, int limit) {
        if (conversation == null || conversation.isHistoryLoaded()) {
            return;
        }
        runOnFx(() -> conversation.setHistoryError(""));
        String convName = toProtocolConversation(conversation);
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildHistory(id, convName, limit));

        future.whenComplete((reply, err) -> {
            if (err != null) {
                String msg = err.getMessage() != null && !err.getMessage().isBlank()
                        ? err.getMessage() : "Failed to load conversation history.";
                runOnFx(() -> conversation.setHistoryError(msg));
                return;
            }
            if (!reply.ok()) {
                String msg = reply.message() != null && !reply.message().isBlank()
                        ? reply.message() : "Failed to load conversation history.";
                runOnFx(() -> conversation.setHistoryError(msg));
                return;
            }
            List<HistoryItem> items = reply.messages() != null ? reply.messages() : List.of();
            List<ChatMessage> converted = new ArrayList<>(items.size());
            List<Long> toAckDelivered = new ArrayList<>();
            for (HistoryItem item : items) {
                boolean incoming = !item.from().equals(sessionState.getCurrentUsername());
                if (incoming && !item.deleted() && item.messageId() > 0) {
                    toAckDelivered.add(item.messageId());
                }
                String text = item.deleted() ? "" : (item.text() != null ? item.text() : "");
                ChatMessage.ReplyQuote quote = toReplyQuote(item.replyTo());
                ChatMessage base = conversation.getType() == Type.GROUP
                        ? ChatMessage.groupHistoryOf(item.messageId(), item.from(), text, item.sentAt(),
                        incoming, item.edited(), item.deleted(), quote)
                        : ChatMessage.ofHistory(item.messageId(), item.from(), text, item.sentAt(),
                        incoming, item.edited(), item.deleted(), quote);
                if (!incoming && !item.deleted()) {
                    if (item.status() != null) {
                        base = base.withReceiptStatus(parseReceiptStatus(item.status()));
                    } else if (item.memberCount() != null) {
                        base = base.withGroupReceipts(
                                item.deliveredCount() != null ? item.deliveredCount() : 0,
                                item.readCount() != null ? item.readCount() : 0,
                                item.memberCount());
                    }
                }
                if (!item.deleted() && item.reactions() != null && !item.reactions().isEmpty()) {
                    base = base.withReactions(toReactionChips(item.reactions()));
                }
                if (!item.deleted() && item.attachment() != null) {
                    base = base.withAttachment(item.attachment());
                }
                converted.add(base);
            }
            if (!toAckDelivered.isEmpty()) {
                queueDelivered(toAckDelivered);
            }
            runOnFx(() -> {
                conversation.setHistoryError("");
                mergeHistoryIntoConversation(conversation, converted);
                sortConversations(conversation.getType() == Type.DIRECT
                        ? sessionState.getDirectConversations()
                        : sessionState.getGroupConversations());
            });
        });
    }

    public void sendDirectMessage(String toUser, String text) {
        sendDirectMessage(toUser, text, null);
    }

    public void sendDirectMessage(String toUser, String text, ChatMessage replyTarget) {
        sendDirectMessage(toUser, text, replyTarget, null, null);
    }

    public void sendDirectMessage(
            String toUser, String text, ChatMessage replyTarget, ServerMessage.AttachmentItem attachment, String explicitClientMsgId) {
        String trimmed = text != null ? text.trim() : "";
        if (toUser == null || toUser.isBlank() || (trimmed.isEmpty() && attachment == null) || !sessionState.isConnected()) {
            return;
        }
        String clientMsgId = (explicitClientMsgId != null && !explicitClientMsgId.isBlank())
                ? explicitClientMsgId
                : UUID.randomUUID().toString();
        String id = requestTracker.nextId();
        Long replyToId = (replyTarget != null && replyTarget.messageId() > 0) ? replyTarget.messageId() : null;
        ChatMessage.ReplyQuote quote = toReplyQuoteFromTarget(replyTarget);
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildSendMessage(
                id, USER_PREFIX + toUser, trimmed, clientMsgId, replyToId,
                attachment != null ? attachment.id() : null));

        ChatMessage optimistic = ChatMessage.of(0L, sessionState.getCurrentUsername(), trimmed, Instant.now(),
                false, false, false, quote).withAttachment(attachment);
        runOnFx(() -> {
            Conversation conv = getOrCreateDirectConversation(toUser, false);
            appendMessageWithSeparator(conv, optimistic);
            sortConversations(sessionState.getDirectConversations());
        });

        future.whenComplete((reply, err) -> {
            if (err != null) {
                notifyError(err.getMessage());
            } else if (!reply.ok()) {
                if ("BLOCKED".equals(reply.error())) {
                    runOnFx(() -> findDirectConversation(toUser)
                            .ifPresent(conv -> conv.getMessages().remove(optimistic)));
                    notifyError("Message could not be delivered");
                } else {
                    notifyError(reply.message());
                }
            } else if (reply.messageId() != null) {
                runOnFx(() -> findDirectConversation(toUser)
                        .ifPresent(conv -> replaceExactMessage(conv, optimistic, optimistic.withMessageId(reply.messageId()))));
            }
        });
    }

    public void sendGroupMessage(String groupName, String text) {
        sendGroupMessage(groupName, text, null);
    }

    public void sendGroupMessage(String groupName, String text, ChatMessage replyTarget) {
        sendGroupMessage(groupName, text, replyTarget, null, null);
    }

    public void sendGroupMessage(
            String groupName, String text, ChatMessage replyTarget, ServerMessage.AttachmentItem attachment, String explicitClientMsgId) {
        String trimmed = text != null ? text.trim() : "";
        if (groupName == null || groupName.isBlank() || (trimmed.isEmpty() && attachment == null) || !sessionState.isConnected()) {
            return;
        }
        String clientMsgId = (explicitClientMsgId != null && !explicitClientMsgId.isBlank())
                ? explicitClientMsgId
                : UUID.randomUUID().toString();
        String id = requestTracker.nextId();
        Long replyToId = (replyTarget != null && replyTarget.messageId() > 0) ? replyTarget.messageId() : null;
        ChatMessage.ReplyQuote quote = toReplyQuoteFromTarget(replyTarget);
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildSendMessage(
                id, GROUP_PREFIX + groupName, trimmed, clientMsgId, replyToId,
                attachment != null ? attachment.id() : null));

        ChatMessage optimistic = ChatMessage.groupOf(0L, sessionState.getCurrentUsername(), trimmed, Instant.now(),
                false, false, false, quote).withAttachment(attachment);
        runOnFx(() -> {
            Conversation conv = getOrCreateGroupConversation(groupName);
            appendMessageWithSeparator(conv, optimistic);
            sortConversations(sessionState.getGroupConversations());
        });

        future.whenComplete((reply, err) -> {
            if (err != null) {
                notifyError(err.getMessage());
            } else if (!reply.ok()) {
                notifyError(reply.message());
            } else if (reply.messageId() != null) {
                runOnFx(() -> findGroupConversation(groupName)
                        .ifPresent(conv -> replaceExactMessage(conv, optimistic, optimistic.withMessageId(reply.messageId()))));
            }
        });
    }

    public CompletableFuture<ActionResult> editMessage(Conversation conv, ChatMessage msg, String newText) {
        if (conv == null || msg == null || msg.messageId() <= 0 || newText == null || newText.isBlank()) {
            return CompletableFuture.completedFuture(ActionResult.fail("Cannot edit message"));
        }
        String trimmed = newText.trim();
        if (trimmed.equals(msg.text())) {
            return CompletableFuture.completedFuture(ActionResult.ok("No changes"));
        }
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildEditMessage(id, msg.messageId(), trimmed));

        CompletableFuture<ActionResult> resultFuture = new CompletableFuture<>();
        future.whenComplete((reply, err) -> {
            if (err != null) {
                notifyError(err.getMessage());
                runOnFx(() -> resultFuture.complete(ActionResult.fail(err.getMessage())));
                return;
            }
            if (!reply.ok()) {
                notifyError(reply.message());
                runOnFx(() -> resultFuture.complete(ActionResult.fail(reply.message())));
                return;
            }
            runOnFx(() -> {
                applyEditToConversation(conv, msg.messageId(), trimmed);
                resultFuture.complete(ActionResult.ok("Edited"));
            });
        });
        return resultFuture;
    }

    public CompletableFuture<ActionResult> deleteMessage(Conversation conv, ChatMessage msg) {
        if (conv == null || msg == null || msg.messageId() <= 0) {
            return CompletableFuture.completedFuture(ActionResult.fail("Cannot delete message"));
        }
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildDeleteMessage(id, msg.messageId()));

        CompletableFuture<ActionResult> resultFuture = new CompletableFuture<>();
        future.whenComplete((reply, err) -> {
            if (err != null) {
                notifyError(err.getMessage());
                runOnFx(() -> resultFuture.complete(ActionResult.fail(err.getMessage())));
                return;
            }
            if (!reply.ok()) {
                notifyError(reply.message());
                runOnFx(() -> resultFuture.complete(ActionResult.fail(reply.message())));
                return;
            }
            runOnFx(() -> {
                applyDeleteToConversation(conv, msg.messageId());
                resultFuture.complete(ActionResult.ok("Deleted"));
            });
        });
        return resultFuture;
    }

    public CompletableFuture<ActionResult> createGroup(String groupName) {
        return sendGroupAction("GROUP_CREATE", groupName);
    }

    public CompletableFuture<ActionResult> joinGroup(String groupName) {
        return sendGroupAction("GROUP_JOIN", groupName);
    }

    public CompletableFuture<ActionResult> leaveGroup(String groupName) {
        return sendGroupAction("GROUP_LEAVE", groupName);
    }

    private CompletableFuture<ActionResult> sendGroupAction(String type, String groupName) {
        if (groupName == null || groupName.isBlank()) {
            return CompletableFuture.completedFuture(ActionResult.fail("Group name is required"));
        }
        if (groupName.contains(",") || groupName.chars().anyMatch(Character::isWhitespace)) {
            return CompletableFuture.completedFuture(ActionResult.fail("Group name cannot contain spaces or ','"));
        }

        String id = requestTracker.nextId();
        CompletableFuture<Reply> replyFuture = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildGroupAction(id, type, groupName));

        CompletableFuture<ActionResult> resultFuture = new CompletableFuture<>();
        replyFuture.whenComplete((reply, err) -> {
            if (err != null) {
                runOnFx(() -> resultFuture.complete(ActionResult.fail(err.getMessage())));
                return;
            }
            if (!reply.ok()) {
                runOnFx(() -> resultFuture.complete(ActionResult.fail(reply.message() != null ? reply.message() : "Action failed")));
                return;
            }
            runOnFx(() -> {
                switch (type) {
                    case "GROUP_CREATE", "GROUP_JOIN" -> {
                        Conversation conv = getOrCreateGroupConversation(groupName);
                        if ("GROUP_JOIN".equals(type)) {
                            conv.getMessages().clear();
                            conv.setUnreadCount(0);
                            conv.setHistoryLoaded(false);
                        } else {
                            conv.setRole("ADMIN");
                            conv.setHistoryLoaded(true);
                        }
                        sessionState.setSelectedConversation(conv);
                    }
                    case "GROUP_LEAVE" -> {
                        sessionState.getGroupConversations().stream()
                                .filter(c -> c.getId().equals(groupName))
                                .forEach(c -> {
                                    c.getMessages().clear();
                                    c.setUnreadCount(0);
                                    c.setHistoryLoaded(false);
                                });
                        sessionState.getGroupConversations().removeIf(c -> c.getId().equals(groupName));
                        Conversation selected = sessionState.getSelectedConversation();
                        if (selected != null && selected.getType() == Type.GROUP && selected.getId().equals(groupName)) {
                            sessionState.setSelectedConversation(null);
                        }
                    }
                    default -> {
                    }
                }
                resultFuture.complete(ActionResult.ok("OK"));
            });
        });
        return resultFuture;
    }

    public void queueDelivered(List<Long> messageIds) {
        if (messageIds == null || messageIds.isEmpty() || manualStop.get()) {
            return;
        }
        synchronized (pendingDeliveredIds) {
            pendingDeliveredIds.addAll(messageIds);
            if (deliveredFlushTask == null || deliveredFlushTask.isDone()) {
                deliveredFlushTask = reconnectScheduler.schedule(this::flushDelivered, 300, TimeUnit.MILLISECONDS);
            }
        }
    }

    public void flushDelivered() {
        List<Long> batch;
        synchronized (pendingDeliveredIds) {
            if (pendingDeliveredIds.isEmpty()) {
                return;
            }
            batch = new ArrayList<>(Math.min(100, pendingDeliveredIds.size()));
            var it = pendingDeliveredIds.iterator();
            while (it.hasNext() && batch.size() < 100) {
                batch.add(it.next());
                it.remove();
            }
            if (!pendingDeliveredIds.isEmpty()) {
                deliveredFlushTask = reconnectScheduler.schedule(this::flushDelivered, 50, TimeUnit.MILLISECONDS);
            }
        }
        if (!batch.isEmpty() && serviceConnected.get() && !manualStop.get()) {
            String id = requestTracker.nextId();
            requestTracker.register(id);
            sendAsync(ServerMessageParser.buildMarkDelivered(id, batch));
        }
    }

    public void markConversationReadUpTo(Conversation conv, long upToMessageId) {
        if (conv == null || upToMessageId <= 0 || !serviceConnected.get() || manualStop.get()) {
            return;
        }
        conv.setUnreadCount(0);
        String id = requestTracker.nextId();
        requestTracker.register(id);
        sendAsync(ServerMessageParser.buildMarkRead(id, toProtocolConversation(conv), upToMessageId));
    }

    public CompletableFuture<ActionResult> setSendReadReceipts(boolean enabled) {
        if (!serviceConnected.get() || manualStop.get()) {
            return CompletableFuture.completedFuture(ActionResult.fail("Not connected"));
        }
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildSetPrivacy(id, enabled));
        CompletableFuture<ActionResult> result = new CompletableFuture<>();
        future.whenComplete((reply, err) -> {
            if (err != null) {
                runOnFx(() -> result.complete(ActionResult.fail(err.getMessage())));
            } else if (!reply.ok()) {
                runOnFx(() -> result.complete(ActionResult.fail(reply.message())));
            } else {
                runOnFx(() -> result.complete(ActionResult.ok("Updated")));
            }
        });
        return result;
    }

    public void sendTyping(Conversation conv, boolean typing) {
        if (conv == null || !serviceConnected.get() || manualStop.get()) {
            return;
        }
        String protoConv = toProtocolConversation(conv);
        long now = System.currentTimeMillis();
        if (typing) {
            Long last = lastTypingTrueMsByConv.get(protoConv);
            if (last != null && now - last < 3_000L) {
                return;
            }
            lastTypingTrueMsByConv.put(protoConv, now);
        } else {
            lastTypingTrueMsByConv.remove(protoConv);
        }
        String id = requestTracker.nextId();
        requestTracker.register(id);
        sendAsync(ServerMessageParser.buildTyping(id, protoConv, typing));
    }

    public void toggleReaction(Conversation conv, ChatMessage msg, String emoji, boolean on) {
        if (conv == null || msg == null || msg.messageId() <= 0 || msg.deleted() || emoji == null) {
            return;
        }
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildReact(id, msg.messageId(), emoji, on));
        future.whenComplete((reply, err) -> {
            if (err != null) {
                notifyError(err.getMessage());
            } else if (!reply.ok()) {
                notifyError(reply.message());
            }
        });
    }

    public CompletableFuture<ActionResult> joinGroupByCode(String code) {
        if (code == null || code.isBlank()) {
            return CompletableFuture.completedFuture(ActionResult.fail("Invite code is required"));
        }
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildGroupJoinByCode(id, code.trim()));
        CompletableFuture<ActionResult> result = new CompletableFuture<>();
        future.whenComplete((reply, err) -> {
            if (err != null) {
                runOnFx(() -> result.complete(ActionResult.fail(err.getMessage())));
            } else if (!reply.ok()) {
                runOnFx(() -> result.complete(ActionResult.fail(reply.message() != null ? reply.message() : "Invalid code")));
            } else {
                runOnFx(() -> {
                    String grpName = reply.group();
                    if (grpName != null) {
                        Conversation conv = getOrCreateGroupConversation(grpName);
                        if (reply.groupId() != null) {
                            conv.setGroupId(reply.groupId());
                        }
                        if (reply.description() != null) {
                            conv.setDescription(reply.description());
                        }
                        conv.setHistoryLoaded(false);
                        sessionState.setSelectedConversation(conv);
                    }
                    result.complete(ActionResult.ok("Joined"));
                });
            }
        });
        return result;
    }

    public CompletableFuture<ActionResult> setGroupRole(String groupName, String user, String role) {
        return sendSimpleGroupRequest(ServerMessageParser.buildGroupSetRole(nextId(), groupName, user, role));
    }

    public CompletableFuture<ActionResult> addGroupMember(String groupName, String user) {
        return sendSimpleGroupRequest(ServerMessageParser.buildGroupMemberAction(nextId(), "GROUP_ADD_MEMBER", groupName, user));
    }

    public CompletableFuture<ActionResult> removeGroupMember(String groupName, String user) {
        return sendSimpleGroupRequest(ServerMessageParser.buildGroupMemberAction(nextId(), "GROUP_REMOVE_MEMBER", groupName, user));
    }

    public CompletableFuture<ActionResult> pinGroupMessage(String groupName, long messageId, boolean on) {
        return sendSimpleGroupRequest(ServerMessageParser.buildGroupPin(nextId(), groupName, messageId, on));
    }

    public CompletableFuture<ActionResult> setGroupMuted(String groupName, boolean muted) {
        CompletableFuture<ActionResult> res = sendSimpleGroupRequest(
                ServerMessageParser.buildGroupMute(nextId(), groupName, muted));
        res.thenAccept(r -> {
            if (r.success()) {
                findGroupConversation(groupName).ifPresent(c -> c.setMuted(muted));
            }
        });
        return res;
    }

    public CompletableFuture<ActionResult> updateGroupInfo(String groupName, String newName, String description) {
        return sendSimpleGroupRequest(
                ServerMessageParser.buildGroupUpdateInfo(nextId(), groupName, newName, description));
    }

    public void requestGroupMembers(String groupName) {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildGroupByField(id, "GROUP_MEMBERS", groupName));
        future.whenComplete((reply, err) -> {
            if (reply != null && reply.ok() && reply.members() != null) {
                runOnFx(() -> findGroupConversation(groupName).ifPresent(conv -> {
                    conv.getMembers().setAll(reply.members());
                    String me = sessionState.getCurrentUsername();
                    reply.members().stream()
                            .filter(m -> m.user().equals(me))
                            .findFirst()
                            .ifPresent(m -> conv.setRole(m.role()));
                }));
            }
        });
    }

    public void requestGroupPins(String groupName) {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildGroupByField(id, "GROUP_PINS", groupName));
        future.whenComplete((reply, err) -> {
            if (reply != null && reply.ok() && reply.pins() != null) {
                runOnFx(() -> findGroupConversation(groupName).ifPresent(conv -> conv.getPins().setAll(reply.pins())));
            }
        });
    }

    public CompletableFuture<ActionResult> fetchGroupInviteCode(String groupName, boolean regenerate) {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildGroupByField(
                id, regenerate ? "GROUP_INVITE_REGENERATE" : "GROUP_INVITE_GET", groupName));
        CompletableFuture<ActionResult> result = new CompletableFuture<>();
        future.whenComplete((reply, err) -> {
            if (err != null) {
                runOnFx(() -> result.complete(ActionResult.fail(err.getMessage())));
            } else if (!reply.ok()) {
                runOnFx(() -> result.complete(ActionResult.fail(reply.message())));
            } else {
                String code = reply.code() != null ? reply.code() : "";
                runOnFx(() -> {
                    findGroupConversation(groupName).ifPresent(c -> c.setInviteCode(code));
                    result.complete(ActionResult.ok(code));
                });
            }
        });
        return result;
    }

    private String nextId() {
        return requestTracker.nextId();
    }

    private CompletableFuture<ActionResult> sendSimpleGroupRequest(String jsonLine) {
        com.fasterxml.jackson.databind.JsonNode parsed;
        String id;
        try {
            parsed = ServerMessageParser.MAPPER.readTree(jsonLine);
            id = parsed.path("id").asText();
        } catch (Exception e) {
            return CompletableFuture.completedFuture(ActionResult.fail("Failed to build request"));
        }
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(jsonLine);
        CompletableFuture<ActionResult> result = new CompletableFuture<>();
        future.whenComplete((reply, err) -> {
            if (err != null) {
                notifyError(err.getMessage());
                runOnFx(() -> result.complete(ActionResult.fail(err.getMessage())));
            } else if (!reply.ok()) {
                notifyError(reply.message());
                runOnFx(() -> result.complete(ActionResult.fail(reply.message() != null ? reply.message() : "Request failed")));
            } else {
                runOnFx(() -> result.complete(ActionResult.ok("OK")));
            }
        });
        return result;
    }

    /**
     * Handles an incoming raw JSON line from {@link ClientConnection}'s reader thread.
     */
    public void handleServerLine(String rawLine) {
        ServerMessage message;
        try {
            message = ServerMessageParser.parse(rawLine);
        } catch (IllegalArgumentException e) {
            return;
        }

        if (message instanceof Reply reply) {
            if (!requestTracker.complete(reply) && !reply.ok()) {
                notifyError(reply.message());
            }
        } else if (message instanceof MessageEvent evt) {
            handleMessageEvent(evt);
        } else if (message instanceof MessageEditedEvent evt) {
            handleMessageEditedEvent(evt);
        } else if (message instanceof MessageDeletedEvent evt) {
            handleMessageDeletedEvent(evt);
        } else if (message instanceof ReceiptEvent evt) {
            handleReceiptEvent(evt);
        } else if (message instanceof TypingEvent evt) {
            handleTypingEvent(evt);
        } else if (message instanceof ReactionEvent evt) {
            handleReactionEvent(evt);
        } else if (message instanceof GroupUpdateEvent evt) {
            handleGroupUpdateEvent(evt);
        } else if (message instanceof StatusEvent status) {
            runOnFx(() -> {
                if (status.online()) {
                    sessionState.getOnlineUsers().add(status.user());
                } else {
                    sessionState.getOnlineUsers().remove(status.user());
                }
                for (Conversation g : sessionState.getGroupConversations()) {
                    for (int i = 0; i < g.getMembers().size(); i++) {
                        GroupMemberItem m = g.getMembers().get(i);
                        if (m.user().equals(status.user())) {
                            g.getMembers().set(i, new GroupMemberItem(m.user(), m.role(), status.online()));
                        }
                    }
                }
                if (!status.user().equals(sessionState.getCurrentUsername())) {
                    Optional<Conversation> existing = findDirectConversation(status.user());
                    if (existing.isPresent()) {
                        existing.get().setOnline(status.online());
                    } else if (status.online()) {
                        getOrCreateDirectConversation(status.user(), true);
                    }
                }
            });
        } else if (message instanceof ServerMessage.ConversationSettingsEvent evt) {
            runOnFx(() -> findConversationByProtocolName(evt.conversation()).ifPresent(conv -> {
                conv.setMuted(evt.muted());
                conv.setArchived(evt.archived());
            }));
        } else if (message instanceof ServerMessage.SessionRevokedEvent evt) {
            manualStop.set(true);
            ClientConnection conn = this.connection;
            if (conn != null) {
                conn.close();
            }
            runOnFx(() -> {
                sessionState.clearCredentials();
                sessionState.setConnected(false);
                if (onReconnectFailedToLogin != null) {
                    String msg = (evt.reason() != null && !evt.reason().isBlank())
                            ? evt.reason()
                            : "Your session was ended. Please log in again.";
                    onReconnectFailedToLogin.accept(msg);
                }
            });
        } else if (message instanceof ServerMessage.IdleTimeoutEvent) {
            ClientConnection conn = this.connection;
            if (conn != null) {
                conn.close();
            }
            handleDisconnect("Connection closed due to inactivity");
        }
    }

    private void sendHeartbeat() {
        if (manualStop.get() || !serviceConnected.get()) {
            return;
        }
        ClientConnection conn = this.connection;
        if (conn == null || !conn.isConnected()) {
            return;
        }
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id, heartbeatTimeoutMs);
        sendAsync(ServerMessageParser.buildPing(id));
        future.whenComplete((reply, err) -> {
            if (manualStop.get() || conn != this.connection) {
                return;
            }
            if (err != null || reply == null || !reply.ok()) {
                conn.close();
                handleDisconnect("Heartbeat timed out");
            }
        });
    }

    private void handleMessageEvent(MessageEvent evt) {
        String conv = evt.conversation();
        String text = evt.deleted() ? "" : (evt.text() != null ? evt.text() : "");
        ChatMessage.ReplyQuote quote = toReplyQuote(evt.replyTo());
        if (conv.startsWith(USER_PREFIX)) {
            String from = evt.from();
            if (!evt.deleted() && evt.messageId() > 0 && !from.equals(sessionState.getCurrentUsername())) {
                queueDelivered(List.of(evt.messageId()));
            }
            runOnFx(() -> {
                Conversation target = getOrCreateDirectConversation(from, true);
                target.setUserTyping(from, false);
                ChatMessage msg = ChatMessage.of(
                        evt.messageId(), from, text, evt.sentAt(), true, evt.edited(), evt.deleted(), quote);
                if (!evt.deleted() && evt.reactions() != null && !evt.reactions().isEmpty()) {
                    msg = msg.withReactions(toReactionChips(evt.reactions()));
                }
                if (!evt.deleted() && evt.attachment() != null) {
                    msg = msg.withAttachment(evt.attachment());
                }
                appendMessageWithSeparator(target, msg);
                if (target.isArchived() && sessionState.isUnarchiveOnMessage()) {
                    target.setArchived(false);
                }
                if (!target.equals(sessionState.getSelectedConversation()) && !target.isMuted()) {
                    target.setUnreadCount(target.getUnreadCount() + 1);
                }
                sortConversations(sessionState.getDirectConversations());
                if (!target.isMuted() && onMessageNotification != null) {
                    onMessageNotification.run();
                }
            });
        } else if (conv.startsWith(GROUP_PREFIX)) {
            String groupName = conv.substring(GROUP_PREFIX.length());
            boolean incoming = !evt.from().equals(sessionState.getCurrentUsername());
            if (incoming && !evt.deleted() && evt.messageId() > 0) {
                queueDelivered(List.of(evt.messageId()));
            }
            runOnFx(() -> {
                Conversation target = getOrCreateGroupConversation(groupName);
                target.setUserTyping(evt.from(), false);
                ChatMessage msg = ChatMessage.groupOf(
                        evt.messageId(), evt.from(), text, evt.sentAt(), incoming, evt.edited(), evt.deleted(), quote);
                if (!evt.deleted() && evt.reactions() != null && !evt.reactions().isEmpty()) {
                    msg = msg.withReactions(toReactionChips(evt.reactions()));
                }
                if (!evt.deleted() && evt.attachment() != null) {
                    msg = msg.withAttachment(evt.attachment());
                }
                appendMessageWithSeparator(target, msg);
                if (target.isArchived() && sessionState.isUnarchiveOnMessage()) {
                    target.setArchived(false);
                }
                if (!target.equals(sessionState.getSelectedConversation()) && !target.isMuted()) {
                    target.setUnreadCount(target.getUnreadCount() + 1);
                }
                sortConversations(sessionState.getGroupConversations());
                if (incoming && !target.isMuted() && onMessageNotification != null) {
                    onMessageNotification.run();
                }
            });
        }
    }

    private void handleMessageEditedEvent(MessageEditedEvent evt) {
        runOnFx(() -> findConversationByProtocolName(evt.conversation())
                .ifPresent(conv -> applyEditToConversation(conv, evt.messageId(), evt.text())));
    }

    private void handleMessageDeletedEvent(MessageDeletedEvent evt) {
        runOnFx(() -> findConversationByProtocolName(evt.conversation())
                .ifPresent(conv -> applyDeleteToConversation(conv, evt.messageId())));
    }

    private void handleReceiptEvent(ReceiptEvent evt) {
        runOnFx(() -> findConversationByProtocolName(evt.conversation()).ifPresent(conv -> {
            if (evt.messageIds() != null && evt.status() != null) {
                ChatMessage.ReceiptStatus st = parseReceiptStatus(evt.status());
                Set<Long> ids = new HashSet<>(evt.messageIds());
                for (int i = 0; i < conv.getMessages().size(); i++) {
                    ChatMessage m = conv.getMessages().get(i);
                    if (!m.daySeparator() && ids.contains(m.messageId())) {
                        conv.getMessages().set(i, m.withReceiptStatus(st));
                    }
                }
            } else if (evt.messageId() != null && evt.memberCount() != null) {
                long targetId = evt.messageId();
                int del = evt.deliveredCount() != null ? evt.deliveredCount() : 0;
                int rd = evt.readCount() != null ? evt.readCount() : 0;
                int mem = evt.memberCount();
                for (int i = 0; i < conv.getMessages().size(); i++) {
                    ChatMessage m = conv.getMessages().get(i);
                    if (!m.daySeparator() && m.messageId() == targetId) {
                        conv.getMessages().set(i, m.withGroupReceipts(del, rd, mem));
                        break;
                    }
                }
            }
        }));
    }

    private void handleTypingEvent(TypingEvent evt) {
        if (evt.user() == null || evt.user().equals(sessionState.getCurrentUsername())) {
            return;
        }
        String key = evt.conversation() + "|" + evt.user();
        ScheduledFuture<?> prev = typingExpireTasks.remove(key);
        if (prev != null) {
            prev.cancel(false);
        }
        if (evt.typing()) {
            ScheduledFuture<?> expire = reconnectScheduler.schedule(() -> runOnFx(() ->
                    findConversationByProtocolName(evt.conversation())
                            .ifPresent(c -> c.setUserTyping(evt.user(), false))),
                    5, TimeUnit.SECONDS);
            typingExpireTasks.put(key, expire);
        }
        runOnFx(() -> findConversationByProtocolName(evt.conversation())
                .ifPresent(conv -> conv.setUserTyping(evt.user(), evt.typing())));
    }

    private void handleReactionEvent(ReactionEvent evt) {
        String me = sessionState.getCurrentUsername();
        runOnFx(() -> findConversationByProtocolName(evt.conversation()).ifPresent(conv -> {
            for (int i = 0; i < conv.getMessages().size(); i++) {
                ChatMessage m = conv.getMessages().get(i);
                if (!m.daySeparator() && m.messageId() == evt.messageId()) {
                    conv.getMessages().set(i, m.withReactionToggled(evt.emoji(), evt.user(), me, evt.on()));
                    break;
                }
            }
        }));
    }

    private void handleGroupUpdateEvent(GroupUpdateEvent evt) {
        String me = sessionState.getCurrentUsername();
        runOnFx(() -> {
            switch (evt.kind()) {
                case "MEMBER_REMOVED", "MEMBER_LEFT" -> {
                    if (me != null && me.equals(evt.user())) {
                        findGroupConversation(evt.group()).ifPresent(conv -> {
                            conv.getMessages().clear();
                            conv.setUnreadCount(0);
                            conv.setHistoryLoaded(false);
                            sessionState.getGroupConversations().remove(conv);
                            if (conv.equals(sessionState.getSelectedConversation())) {
                                sessionState.setSelectedConversation(null);
                            }
                        });
                        if ("MEMBER_REMOVED".equals(evt.kind()) && onErrorNotice != null) {
                            onErrorNotice.accept("You were removed from group '" + evt.group() + "'.");
                        }
                    } else {
                        findGroupConversation(evt.group()).ifPresent(conv -> {
                            if (!conv.getMembers().isEmpty() || conv.equals(sessionState.getSelectedConversation())) {
                                requestGroupMembers(evt.group());
                            }
                        });
                    }
                }
                case "MEMBER_ADDED" -> {
                    if (me != null && me.equals(evt.user())) {
                        Conversation conv = getOrCreateGroupConversation(evt.group());
                        if (evt.role() != null) {
                            conv.setRole(evt.role());
                        }
                        requestGroups();
                    } else {
                        findGroupConversation(evt.group()).ifPresent(conv -> {
                            if (!conv.getMembers().isEmpty() || conv.equals(sessionState.getSelectedConversation())) {
                                requestGroupMembers(evt.group());
                            }
                        });
                    }
                }
                case "ROLE_CHANGED" -> {
                    findGroupConversation(evt.group()).ifPresent(conv -> {
                        if (me != null && me.equals(evt.user()) && evt.role() != null) {
                            conv.setRole(evt.role());
                        }
                        if (!conv.getMembers().isEmpty() || conv.equals(sessionState.getSelectedConversation())) {
                            requestGroupMembers(evt.group());
                        }
                    });
                }
                case "PINS_CHANGED" -> {
                    findGroupConversation(evt.group()).ifPresent(conv -> {
                        if (!conv.getPins().isEmpty() || conv.equals(sessionState.getSelectedConversation())) {
                            requestGroupPins(evt.group());
                        }
                    });
                }
                case "INFO_CHANGED" -> {
                    String lookup = evt.oldName() != null ? evt.oldName() : evt.group();
                    findGroupConversation(lookup).ifPresent(conv -> {
                        if (evt.name() != null) {
                            conv.renameGroup(evt.name());
                        }
                        if (evt.description() != null) {
                            conv.setDescription(evt.description());
                        }
                        sortConversations(sessionState.getGroupConversations());
                    });
                }
                case "INVITE_REGENERATED" -> findGroupConversation(evt.group()).ifPresent(c -> c.setInviteCode(""));
                default -> {
                }
            }
        });
    }

    private void applyGroupSummaries(List<GroupSummaryItem> summaries) {
        for (GroupSummaryItem s : summaries) {
            Conversation conv = getOrCreateGroupConversation(s.name());
            conv.setGroupId(s.id());
            conv.setDescription(s.description());
            conv.setRole(s.role());
            conv.setMuted(s.muted());
            requestHistoryIfNeeded(conv, 50);
        }
        sortConversations(sessionState.getGroupConversations());
    }

    private static ChatMessage.ReceiptStatus parseReceiptStatus(String status) {
        if (status == null) {
            return ChatMessage.ReceiptStatus.SENT;
        }
        return switch (status.toUpperCase()) {
            case "READ" -> ChatMessage.ReceiptStatus.READ;
            case "DELIVERED" -> ChatMessage.ReceiptStatus.DELIVERED;
            default -> ChatMessage.ReceiptStatus.SENT;
        };
    }

    private static List<ChatMessage.ReactionChip> toReactionChips(List<ReactionItem> items) {
        List<ChatMessage.ReactionChip> chips = new ArrayList<>(items.size());
        for (ReactionItem item : items) {
            chips.add(new ChatMessage.ReactionChip(item.emoji(), item.count(), item.mine(), item.users()));
        }
        return List.copyOf(chips);
    }

    private Optional<Conversation> findConversationByProtocolName(String convName) {
        if (convName == null) {
            return Optional.empty();
        }
        if (convName.startsWith(USER_PREFIX)) {
            return findDirectConversation(convName.substring(USER_PREFIX.length()));
        }
        if (convName.startsWith(GROUP_PREFIX)) {
            return findGroupConversation(convName.substring(GROUP_PREFIX.length()));
        }
        return Optional.empty();
    }

    private static void replaceExactMessage(Conversation conv, ChatMessage oldMsg, ChatMessage newMsg) {
        int idx = conv.getMessages().indexOf(oldMsg);
        if (idx >= 0) {
            conv.getMessages().set(idx, newMsg);
        }
    }

    private static void applyEditToConversation(Conversation conv, long messageId, String newText) {
        for (int i = 0; i < conv.getMessages().size(); i++) {
            ChatMessage m = conv.getMessages().get(i);
            if (!m.daySeparator() && m.messageId() == messageId) {
                conv.getMessages().set(i, m.withEdited(newText));
                break;
            }
        }
    }

    private static void applyDeleteToConversation(Conversation conv, long messageId) {
        for (int i = 0; i < conv.getMessages().size(); i++) {
            ChatMessage m = conv.getMessages().get(i);
            if (m.daySeparator()) {
                continue;
            }
            if (m.messageId() == messageId) {
                conv.getMessages().set(i, m.withDeleted());
            } else if (m.replyTo() != null && m.replyTo().messageId() == messageId) {
                conv.getMessages().set(i, m.withReplyDeleted());
            }
        }
    }

    private static ChatMessage.ReplyQuote toReplyQuote(ReplyPreview rp) {
        if (rp == null) {
            return null;
        }
        return new ChatMessage.ReplyQuote(rp.messageId(), rp.from(), rp.preview(), rp.deleted());
    }

    private static ChatMessage.ReplyQuote toReplyQuoteFromTarget(ChatMessage target) {
        if (target == null || target.messageId() <= 0) {
            return null;
        }
        String preview = null;
        if (!target.deleted()) {
            if (target.text() != null && !target.text().isEmpty()) {
                preview = target.text().length() <= 100 ? target.text() : target.text().substring(0, 100);
            } else if (target.attachment() != null) {
                preview = "attachment";
            }
        }
        return new ChatMessage.ReplyQuote(target.messageId(), target.sender(), preview, target.deleted());
    }

    public void handleDisconnect(String reason) {
        requestTracker.failAll("Disconnected: " + reason);
        serviceConnected.set(false);

        runOnFx(() -> {
            sessionState.setConnected(false);
            if (onDisconnected != null) {
                onDisconnected.accept(reason);
            }
        });

        if (!manualStop.get() && !sessionState.getSessionToken().isEmpty()) {
            scheduleNextReconnect();
        }
    }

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
            String token = sessionState.getSessionToken();

            if (token == null || token.isBlank()) {
                return;
            }

            AuthResult result = authService.resume(
                    host,
                    port,
                    sessionState.isTlsEnabled(),
                    sessionState.getTrustedCertPath(),
                    token,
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
                requestBlockedUsers();
                requestConversationSettings();
                requestPreferences();
            } else {
                String err = result.errorMessage() != null ? result.errorMessage() : "Disconnected";
                if ("INVALID_TOKEN".equals(result.errorCode())) {
                    manualStop.set(true);
                    runOnFx(() -> {
                        sessionState.clearCredentials();
                        sessionState.setConnected(false);
                        if (onReconnectFailedToLogin != null) {
                            onReconnectFailedToLogin.accept("Your session expired, please log in again.");
                        }
                    });
                    return;
                }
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
                    String id = requestTracker.nextId();
                    CompletableFuture<Reply> logoutFuture = requestTracker.register(id, 2000L);
                    connection.send(ServerMessageParser.buildSimple(id, "LOGOUT"));
                    try {
                        logoutFuture.get(2, TimeUnit.SECONDS);
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            } finally {
                requestTracker.close();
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
        requestTracker.close();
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
                notifyError("Failed to send: " + e.getMessage());
            }
        });
    }

    private void notifyError(String message) {
        runOnFx(() -> {
            if (onErrorNotice != null) {
                onErrorNotice.accept(message);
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

    public Conversation getOrCreateDirectConversation(String username, boolean online) {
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

    private Optional<Conversation> findGroupConversation(String groupName) {
        return sessionState.getGroupConversations().stream()
                .filter(c -> c.getId().equals(groupName))
                .findFirst();
    }

    private static String toProtocolConversation(Conversation conv) {
        return (conv.getType() == Type.DIRECT ? USER_PREFIX : GROUP_PREFIX) + conv.getId();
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

    public CompletableFuture<List<String>> requestBlockedUsers() {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildSimple(id, "BLOCKED_LIST"));
        return future.thenApply(reply -> {
            if (reply != null && reply.ok()) {
                List<String> blocked = ServerMessageParser.extractBlockedList(reply);
                runOnFx(() -> {
                    sessionState.getBlockedUsers().clear();
                    sessionState.getBlockedUsers().addAll(blocked);
                });
                return blocked;
            }
            return List.<String>of();
        }).exceptionally(ex -> List.of());
    }

    public CompletableFuture<ActionResult> blockUser(String username) {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildBlockUser(id, username));
        return future.thenApply(reply -> {
            if (reply != null && reply.ok()) {
                runOnFx(() -> {
                    sessionState.getBlockedUsers().add(username);
                    findDirectConversation(username).ifPresent(c -> {
                        c.setOnline(false);
                        c.setLastSeenText("");
                    });
                });
                return ActionResult.ok("Blocked " + username);
            }
            return ActionResult.fail(reply != null && reply.message() != null ? reply.message() : "Failed to block user");
        }).exceptionally(ex -> ActionResult.fail(ex.getMessage()));
    }

    public CompletableFuture<ActionResult> unblockUser(String username) {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildUnblockUser(id, username));
        return future.thenApply(reply -> {
            if (reply != null && reply.ok()) {
                runOnFx(() -> sessionState.getBlockedUsers().remove(username));
                requestOnlineUsers();
                return ActionResult.ok("Unblocked " + username);
            }
            return ActionResult.fail(reply != null && reply.message() != null ? reply.message() : "Failed to unblock user");
        }).exceptionally(ex -> ActionResult.fail(ex.getMessage()));
    }

    public CompletableFuture<List<ServerMessage.UserSearchItem>> searchUsers(String query, int limit) {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildSearchUsers(id, query, limit));
        return future.thenApply(reply -> {
            if (reply != null && reply.ok()) {
                return ServerMessageParser.extractUserSearchResults(reply);
            }
            return List.<ServerMessage.UserSearchItem>of();
        }).exceptionally(ex -> List.of());
    }

    public CompletableFuture<List<ServerMessage.MessageSearchItem>> searchMessages(
            String conversation, String query, String from, String to, int limit, Long before) {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildSearchMessages(id, conversation, query, from, to, limit, before));
        return future.thenApply(reply -> {
            if (reply != null && reply.ok()) {
                return ServerMessageParser.extractMessageSearchResults(reply);
            }
            return List.<ServerMessage.MessageSearchItem>of();
        }).exceptionally(ex -> List.of());
    }

    public void requestConversationSettings() {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildSimple(id, "CONVERSATION_SETTINGS_LIST"));
        future.whenComplete((reply, err) -> {
            if (reply != null && reply.ok()) {
                List<ServerMessage.ConversationSettingItem> list = ServerMessageParser.extractConversationSettings(reply);
                runOnFx(() -> {
                    for (ServerMessage.ConversationSettingItem item : list) {
                        findConversationByProtocolName(item.conversation()).ifPresent(conv -> {
                            conv.setMuted(item.muted());
                            conv.setArchived(item.archived());
                        });
                    }
                });
            }
        });
    }

    public CompletableFuture<ActionResult> setConversationSettings(Conversation conv, Boolean muted, Boolean archived) {
        if (conv == null) {
            return CompletableFuture.completedFuture(ActionResult.fail("No conversation selected"));
        }
        String protoConv = toProtocolConversation(conv);
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildSetConversationSettings(id, protoConv, muted, archived));
        return future.thenApply(reply -> {
            if (reply != null && reply.ok()) {
                runOnFx(() -> {
                    if (muted != null) conv.setMuted(muted);
                    if (archived != null) conv.setArchived(archived);
                });
                return ActionResult.ok("Updated");
            }
            return ActionResult.fail(reply != null && reply.message() != null ? reply.message() : "Failed to update settings");
        }).exceptionally(ex -> ActionResult.fail(ex.getMessage()));
    }

    public CompletableFuture<ActionResult> changePassword(String oldPassword, String newPassword) {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildChangePassword(id, oldPassword, newPassword));
        return future.thenApply(reply -> {
            if (reply != null && reply.ok()) {
                return ActionResult.ok("Password changed");
            }
            return ActionResult.fail(reply != null && reply.message() != null ? reply.message() : "Password change failed");
        }).exceptionally(ex -> ActionResult.fail(ex.getMessage()));
    }

    public CompletableFuture<ActionResult> logoutOtherSessions() {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildSimple(id, "LOGOUT_OTHER_SESSIONS"));
        return future.thenApply(reply -> {
            if (reply != null && reply.ok()) {
                return ActionResult.ok("Other sessions logged out");
            }
            return ActionResult.fail(reply != null && reply.message() != null ? reply.message() : "Failed to log out other sessions");
        }).exceptionally(ex -> ActionResult.fail(ex.getMessage()));
    }

    public CompletableFuture<Reply> getProfile(String username) {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildGetProfile(id, username));
        return future;
    }

    public CompletableFuture<ActionResult> updateProfile(String displayName, String bio, String avatarAttachmentId) {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildUpdateProfile(id, displayName, bio, avatarAttachmentId));
        return future.thenApply(reply -> {
            if (reply != null && reply.ok()) {
                runOnFx(() -> {
                    if (displayName != null) sessionState.setDisplayName(displayName);
                    if (bio != null) sessionState.setBio(bio);
                    if (avatarAttachmentId != null) sessionState.setAvatarAttachmentId(avatarAttachmentId);
                });
                return ActionResult.ok("Profile updated");
            }
            return ActionResult.fail(reply != null && reply.message() != null ? reply.message() : "Failed to update profile");
        }).exceptionally(ex -> ActionResult.fail(ex.getMessage()));
    }

    public void requestPreferences() {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildSimple(id, "GET_PREFERENCES"));
        future.whenComplete((reply, err) -> {
            if (reply != null && reply.ok() && reply.raw() != null) {
                var raw = reply.raw();
                runOnFx(() -> {
                    if (raw.has("desktopNotifications")) {
                        sessionState.setDesktopNotifications(raw.get("desktopNotifications").asBoolean(false));
                    }
                    if (raw.has("notifyMentionsOrDms")) {
                        sessionState.setNotifyMentionsOrDms(raw.get("notifyMentionsOrDms").asBoolean(false));
                    }
                    if (raw.has("unarchiveOnMessage")) {
                        sessionState.setUnarchiveOnMessage(raw.get("unarchiveOnMessage").asBoolean(false));
                    }
                });
            }
        });
    }

    public CompletableFuture<ActionResult> setPreferences(
            Boolean soundEnabled, Boolean desktopNotifications, Boolean notifyMentionsOrDms,
            Boolean sendReadReceipts, Boolean unarchiveOnMessage) {
        String id = requestTracker.nextId();
        CompletableFuture<Reply> future = requestTracker.register(id);
        sendAsync(ServerMessageParser.buildSetPreferences(
                id, soundEnabled, desktopNotifications, notifyMentionsOrDms, sendReadReceipts, unarchiveOnMessage));
        return future.thenApply(reply -> {
            if (reply != null && reply.ok()) {
                runOnFx(() -> {
                    if (desktopNotifications != null) sessionState.setDesktopNotifications(desktopNotifications);
                    if (notifyMentionsOrDms != null) sessionState.setNotifyMentionsOrDms(notifyMentionsOrDms);
                    if (unarchiveOnMessage != null) sessionState.setUnarchiveOnMessage(unarchiveOnMessage);
                });
                return ActionResult.ok("Preferences saved");
            }
            return ActionResult.fail(reply != null && reply.message() != null ? reply.message() : "Failed to save preferences");
        }).exceptionally(ex -> ActionResult.fail(ex.getMessage()));
    }

    private static void runOnFx(Runnable action) {
        if (Platform.isFxApplicationThread()) {
            action.run();
        } else {
            Platform.runLater(action);
        }
    }
}
