package com.surya.chat.client.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.client.model.ChatMessage;
import com.surya.chat.client.model.Conversation;
import com.surya.chat.client.model.SessionState;
import com.surya.chat.client.net.ClientConnection;
import javafx.application.Platform;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @BeforeAll
    static void initJavaFx() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        try {
            Platform.startup(latch::countDown);
        } catch (IllegalStateException alreadyStarted) {
            latch.countDown();
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS));
    }

    @Test
    void handlesIncomingMessagesUnreadCountErrorAndLogout() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CountDownLatch sawMsg = new CountDownLatch(1);
            CountDownLatch sawLogout = new CountDownLatch(1);
            AtomicReference<JsonNode> receivedOnServer = new AtomicReference<>();

            Thread serverThread = new Thread(() -> {
                try (Socket s = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        JsonNode req = MAPPER.readTree(line);
                        String type = req.path("type").asText();
                        String id = req.path("id").asText();
                        if ("SEND_MESSAGE".equals(type)) {
                            receivedOnServer.set(req);
                            out.println("{\"id\":\"" + id + "\",\"ok\":true,\"messageId\":1,\"sentAt\":\"2026-12-06T10:00:00Z\"}");
                            sawMsg.countDown();
                        } else if ("LOGOUT".equals(type)) {
                            out.println("{\"id\":\"" + id + "\",\"ok\":true}");
                            sawLogout.countDown();
                            break;
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            SessionState state = new SessionState();
            state.setCurrentUsername("surya");
            state.setConnected(true);

            AtomicReference<String> errorRef = new AtomicReference<>();
            CountDownLatch errorLatch = new CountDownLatch(1);

            AtomicReference<ChatService> serviceRef = new AtomicReference<>();
            ClientConnection conn = new ClientConnection(
                    line -> serviceRef.get().handleServerLine(line),
                    reason -> serviceRef.get().handleDisconnect(reason)
            );
            ChatService service = new ChatService(state, conn, err -> {
                errorRef.set(err);
                errorLatch.countDown();
            }, null);
            serviceRef.set(service);

            conn.connect("127.0.0.1", server.getLocalPort());

            // Send outgoing message and ignore blank
            service.sendDirectMessage("bob", "   ");
            service.sendDirectMessage("bob", "hi bob");
            assertTrue(sawMsg.await(3, TimeUnit.SECONDS));
            assertEquals("user:bob", receivedOnServer.get().path("conversation").asText());
            assertEquals("hi bob", receivedOnServer.get().path("text").asText());
            assertFalse(receivedOnServer.get().path("clientMsgId").asText().isBlank());

            // Receive incoming message from alice while bob (or none) is selected -> unread=1
            service.handleServerLine("{\"event\":\"MESSAGE\",\"messageId\":10,\"conversation\":\"user:alice\",\"from\":\"alice\",\"text\":\"hello surya\",\"sentAt\":\"2026-12-06T10:00:00Z\"}");
            service.handleServerLine("{\"id\":\"untracked\",\"ok\":false,\"error\":\"NOT_FOUND\",\"message\":\"User not found: ghost\"}");
            assertTrue(errorLatch.await(3, TimeUnit.SECONDS));
            assertEquals("User not found: ghost", errorRef.get());

            CompletableFuture<Void> checked = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    Conversation alice = state.getDirectConversations().stream()
                            .filter(c -> c.getId().equals("alice"))
                            .findFirst()
                            .orElseThrow();
                    assertEquals(1, alice.getUnreadCount());
                    assertEquals(2, alice.getMessages().size()); // Today + msg

                    service.openDirectConversation("alice");
                    assertEquals(0, alice.getUnreadCount());
                    checked.complete(null);
                } catch (Throwable t) {
                    checked.completeExceptionally(t);
                }
            });
            checked.get(5, TimeUnit.SECONDS);

            CountDownLatch loggedOut = new CountDownLatch(1);
            service.logout(loggedOut::countDown);
            assertTrue(sawLogout.await(3, TimeUnit.SECONDS));
            assertTrue(loggedOut.await(3, TimeUnit.SECONDS));
            assertFalse(conn.isConnected());
        }
    }

    @Test
    void loadsHistoryWithDaySeparatorsDeduplicatesAndIgnoresStrayHistory() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CountDownLatch historyRequested = new CountDownLatch(1);
            Thread serverThread = new Thread(() -> {
                try (Socket s = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        JsonNode req = MAPPER.readTree(line);
                        String id = req.path("id").asText();
                        String type = req.path("type").asText();
                        if ("HISTORY".equals(type) && "user:bob".equals(req.path("conversation").asText())) {
                            java.time.Instant yesterday = java.time.Instant.now().minus(java.time.Duration.ofDays(1));
                            java.time.Instant today = java.time.Instant.now();
                            out.println("{\"id\":\"" + id + "\",\"ok\":true,\"messages\":["
                                    + "{\"messageId\":1,\"from\":\"bob\",\"text\":\"yesterday msg\",\"sentAt\":\"" + yesterday + "\"},"
                                    + "{\"messageId\":2,\"from\":\"surya\",\"text\":\"today msg\",\"sentAt\":\"" + today + "\"}"
                                    + "]}");
                            historyRequested.countDown();
                        } else if ("GROUP_CREATE".equals(type) && "team".equals(req.path("name").asText())) {
                            out.println("{\"id\":\"" + id + "\",\"ok\":true}");
                        } else if ("GROUP_CREATE".equals(type) && "dup".equals(req.path("name").asText())) {
                            out.println("{\"id\":\"" + id + "\",\"ok\":false,\"error\":\"GROUP_EXISTS\",\"message\":\"Group already exists: dup\"}");
                        } else if ("GROUP_LEAVE".equals(type) && "team".equals(req.path("name").asText())) {
                            out.println("{\"id\":\"" + id + "\",\"ok\":true}");
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            SessionState state = new SessionState();
            state.setCurrentUsername("surya");
            state.setConnected(true);

            AtomicReference<ChatService> serviceRef = new AtomicReference<>();
            ClientConnection conn = new ClientConnection(
                    line -> serviceRef.get().handleServerLine(line),
                    reason -> serviceRef.get().handleDisconnect(reason)
            );
            ChatService service = new ChatService(state, conn, null, null);
            serviceRef.set(service);
            conn.connect("127.0.0.1", server.getLocalPort());

            // Stray HISTORY reply with unknown request id must be ignored
            Conversation bob = new Conversation("bob", Conversation.Type.DIRECT, true, 0);
            CompletableFuture<Void> addBob = new CompletableFuture<>();
            Platform.runLater(() -> {
                state.getDirectConversations().add(bob);
                addBob.complete(null);
            });
            addBob.get(3, TimeUnit.SECONDS);

            service.handleServerLine("{\"id\":\"stray-id\",\"ok\":true,\"messages\":[{\"messageId\":99,\"from\":\"bob\",\"text\":\"stray\",\"sentAt\":\"2026-12-06T09:00:00Z\"}]}");
            assertEquals(0, bob.getMessages().size());

            // Request history
            service.requestHistoryIfNeeded(bob, 50);
            assertTrue(historyRequested.await(5, TimeUnit.SECONDS));
            waitForFxCondition(() -> bob.isHistoryLoaded() && bob.getMessages().size() == 4, 5000);

            CompletableFuture<Void> checkHist = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    // Yesterday separator + yesterday msg + Today separator + today msg = 4 items
                    assertEquals(4, bob.getMessages().size());
                    assertTrue(bob.getMessages().get(0).daySeparator());
                    assertEquals("Yesterday", bob.getMessages().get(0).text());
                    assertEquals("yesterday msg", bob.getMessages().get(1).text());
                    assertTrue(bob.getMessages().get(2).daySeparator());
                    assertEquals("Today", bob.getMessages().get(2).text());
                    assertEquals("today msg", bob.getMessages().get(3).text());
                    assertTrue(bob.isHistoryLoaded());

                    // Reopening must not duplicate
                    service.requestHistoryIfNeeded(bob, 50);
                    assertEquals(4, bob.getMessages().size());
                    checkHist.complete(null);
                } catch (Throwable t) {
                    checkHist.completeExceptionally(t);
                }
            });
            checkHist.get(5, TimeUnit.SECONDS);

            // Group create + duplicate error + incoming group message + leave
            ChatService.ActionResult created = service.createGroup("team").get(3, TimeUnit.SECONDS);
            assertTrue(created.success());

            ChatService.ActionResult dup = service.createGroup("dup").get(3, TimeUnit.SECONDS);
            assertFalse(dup.success());
            assertEquals("Group already exists: dup", dup.message());

            service.handleServerLine("{\"event\":\"MESSAGE\",\"messageId\":3,\"conversation\":\"group:team\",\"from\":\"alice\",\"text\":\"hi team\",\"sentAt\":\"2026-12-06T11:00:00Z\"}");
            waitForFxCondition(() -> state.getGroupConversations().stream()
                    .anyMatch(c -> c.getId().equals("team") && !c.getMessages().isEmpty()), 5000);
            CompletableFuture<Void> checkGroup = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    Conversation team = state.getGroupConversations().stream()
                            .filter(c -> c.getId().equals("team"))
                            .findFirst()
                            .orElseThrow();
                    assertTrue(team.getMessages().stream().anyMatch(m -> !m.daySeparator() && m.showSender() && "alice".equals(m.sender())));
                    checkGroup.complete(null);
                } catch (Throwable t) {
                    checkGroup.completeExceptionally(t);
                }
            });
            checkGroup.get(5, TimeUnit.SECONDS);

            ChatService.ActionResult left = service.leaveGroup("team").get(3, TimeUnit.SECONDS);
            assertTrue(left.success());
            CompletableFuture<Void> checkAfterLeave = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    assertTrue(state.getGroupConversations().stream().noneMatch(c -> c.getId().equals("team")));
                    checkAfterLeave.complete(null);
                } catch (Throwable t) {
                    checkAfterLeave.completeExceptionally(t);
                }
            });
            checkAfterLeave.get(5, TimeUnit.SECONDS);
            service.shutdown();
        }
    }

    @Test
    void replyEditDeleteAndUnknownMessageEvents() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CompletableFuture<Long> capturedReplyTo = new CompletableFuture<>();
            CompletableFuture<String> capturedEditText = new CompletableFuture<>();
            CompletableFuture<Long> capturedDeleteId = new CompletableFuture<>();

            Thread serverThread = new Thread(() -> {
                try (Socket s = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        JsonNode req = MAPPER.readTree(line);
                        String id = req.path("id").asText();
                        String type = req.path("type").asText();
                        if ("SEND_MESSAGE".equals(type)) {
                            if (req.has("replyTo") && !req.get("replyTo").isNull()) {
                                capturedReplyTo.complete(req.get("replyTo").asLong());
                            }
                            out.println("{\"id\":\"" + id + "\",\"ok\":true,\"messageId\":102,\"sentAt\":\"2026-12-07T10:05:00Z\"}");
                        } else if ("EDIT_MESSAGE".equals(type)) {
                            capturedEditText.complete(req.path("text").asText());
                            out.println("{\"id\":\"" + id + "\",\"ok\":true}");
                        } else if ("DELETE_MESSAGE".equals(type)) {
                            capturedDeleteId.complete(req.path("messageId").asLong());
                            out.println("{\"id\":\"" + id + "\",\"ok\":true}");
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            SessionState state = new SessionState();
            state.setCurrentUsername("surya");
            state.setConnected(true);

            AtomicReference<ChatService> serviceRef = new AtomicReference<>();
            ClientConnection conn = new ClientConnection(
                    line -> serviceRef.get().handleServerLine(line),
                    reason -> {}
            );
            conn.connect("127.0.0.1", server.getLocalPort());
            ChatService service = new ChatService(state, conn, err -> {}, err -> {});
            serviceRef.set(service);

            Conversation bob = new Conversation("bob", Conversation.Type.DIRECT, true, 0);
            ChatMessage target = ChatMessage.of(101L, "bob", "Hey", java.time.Instant.now(), true, false, false, null);
            CompletableFuture<Void> seed = new CompletableFuture<>();
            Platform.runLater(() -> {
                state.getDirectConversations().add(bob);
                bob.getMessages().add(target);
                seed.complete(null);
            });
            seed.get(5, TimeUnit.SECONDS);

            // Send reply to msg 101
            service.sendDirectMessage("bob", "Reply text", target);
            assertEquals(101L, capturedReplyTo.get(5, TimeUnit.SECONDS));

            // Wait for optimistic reply to receive messageId 102
            long deadline = System.currentTimeMillis() + 5000;
            ChatMessage sentReply = null;
            while (System.currentTimeMillis() < deadline) {
                CompletableFuture<ChatMessage> f = new CompletableFuture<>();
                Platform.runLater(() -> f.complete(bob.getMessages().size() >= 2 ? bob.getMessages().get(1) : null));
                ChatMessage m = f.get(5, TimeUnit.SECONDS);
                if (m != null && m.messageId() == 102L) {
                    sentReply = m;
                    break;
                }
                Thread.sleep(20);
            }
            assertTrue(sentReply != null && sentReply.messageId() == 102L);

            // Edit message 102
            service.editMessage(bob, sentReply, "Edited reply");
            assertEquals("Edited reply", capturedEditText.get(5, TimeUnit.SECONDS));

            // Delete message 102 -> lastMessagePreview becomes "message deleted"
            service.deleteMessage(bob, sentReply);
            assertEquals(102L, capturedDeleteId.get(5, TimeUnit.SECONDS));

            // Unknown messageId in MESSAGE_EDITED / MESSAGE_DELETED should be ignored cleanly
            service.handleServerLine("{\"event\":\"MESSAGE_EDITED\",\"conversation\":\"user:bob\",\"messageId\":99999,\"text\":\"x\",\"editedAt\":\"2026-12-07T10:06:00Z\"}");
            service.handleServerLine("{\"event\":\"MESSAGE_DELETED\",\"conversation\":\"user:bob\",\"messageId\":99999,\"deletedAt\":\"2026-12-07T10:07:00Z\"}");

            CompletableFuture<Void> verify = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    ChatMessage m = bob.getMessages().get(1);
                    assertTrue(m.deleted());
                    assertEquals("message deleted", bob.getLastMessagePreview());
                    verify.complete(null);
                } catch (Throwable t) {
                    verify.completeExceptionally(t);
                }
            });
            verify.get(5, TimeUnit.SECONDS);
            service.shutdown();
        }
    }

    @Test
    void batchedMarkDeliveredTypingDisplayPrivacyAndReactions() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CompletableFuture<JsonNode> markDeliveredReq = new CompletableFuture<>();
            CompletableFuture<Boolean> privacySent = new CompletableFuture<>();
            CompletableFuture<JsonNode> reactReq = new CompletableFuture<>();

            Thread serverThread = new Thread(() -> {
                try (Socket s = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        JsonNode req = MAPPER.readTree(line);
                        String id = req.path("id").asText();
                        String type = req.path("type").asText();
                        if ("MARK_DELIVERED".equals(type)) {
                            markDeliveredReq.complete(req);
                            out.println("{\"id\":\"" + id + "\",\"ok\":true}");
                        } else if ("SET_PRIVACY".equals(type)) {
                            privacySent.complete(req.path("sendReadReceipts").asBoolean());
                            out.println("{\"id\":\"" + id + "\",\"ok\":true}");
                        } else if ("REACT".equals(type)) {
                            reactReq.complete(req);
                            out.println("{\"id\":\"" + id + "\",\"ok\":true}");
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            SessionState state = new SessionState();
            state.setCurrentUsername("surya");
            state.setConnected(true);
            AtomicReference<ChatService> serviceRef = new AtomicReference<>();
            ClientConnection conn = new ClientConnection(
                    line -> serviceRef.get().handleServerLine(line),
                    reason -> {}
            );
            conn.connect("127.0.0.1", server.getLocalPort());
            ChatService service = new ChatService(state, conn, err -> {}, err -> {});
            serviceRef.set(service);

            // 1. Two incoming MESSAGE events are batched into one MARK_DELIVERED after ~300ms
            service.handleServerLine("{\"event\":\"MESSAGE\",\"messageId\":10,\"conversation\":\"user:bob\",\"from\":\"bob\",\"text\":\"one\",\"sentAt\":\"2026-12-08T10:00:00Z\",\"edited\":false,\"deleted\":false,\"replyTo\":null,\"reactions\":[]}");
            service.handleServerLine("{\"event\":\"MESSAGE\",\"messageId\":11,\"conversation\":\"user:bob\",\"from\":\"bob\",\"text\":\"two\",\"sentAt\":\"2026-12-08T10:00:01Z\",\"edited\":false,\"deleted\":false,\"replyTo\":null,\"reactions\":[]}");

            JsonNode md = markDeliveredReq.get(3, TimeUnit.SECONDS);
            assertEquals(2, md.path("messageIds").size());
            assertEquals(10L, md.path("messageIds").get(0).asLong());
            assertEquals(11L, md.path("messageIds").get(1).asLong());

            // 2. Typing display texts in direct & group chats (own typing ignored)
            CompletableFuture<Void> seedGroup = new CompletableFuture<>();
            Platform.runLater(() -> {
                state.getGroupConversations().add(new Conversation("team", Conversation.Type.GROUP, false, 0));
                seedGroup.complete(null);
            });
            seedGroup.get(5, TimeUnit.SECONDS);

            service.handleServerLine("{\"event\":\"TYPING\",\"conversation\":\"user:bob\",\"user\":\"surya\",\"typing\":true}");
            service.handleServerLine("{\"event\":\"TYPING\",\"conversation\":\"user:bob\",\"user\":\"bob\",\"typing\":true}");
            service.handleServerLine("{\"event\":\"TYPING\",\"conversation\":\"group:team\",\"user\":\"alice\",\"typing\":true}");
            service.handleServerLine("{\"event\":\"TYPING\",\"conversation\":\"group:team\",\"user\":\"bob\",\"typing\":true}");

            CompletableFuture<Void> checkTyping2 = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    Conversation bobConv = state.getDirectConversations().stream().filter(c -> c.getId().equals("bob")).findFirst().orElseThrow();
                    Conversation teamConv = state.getGroupConversations().stream().filter(c -> c.getId().equals("team")).findFirst().orElseThrow();
                    assertEquals("bob is typing...", bobConv.getTypingText());
                    assertEquals("alice and bob are typing...", teamConv.getTypingText());
                    checkTyping2.complete(null);
                } catch (Throwable t) {
                    checkTyping2.completeExceptionally(t);
                }
            });
            checkTyping2.get(5, TimeUnit.SECONDS);

            service.handleServerLine("{\"event\":\"TYPING\",\"conversation\":\"group:team\",\"user\":\"charlie\",\"typing\":true}");
            CompletableFuture<Void> checkTyping3 = new CompletableFuture<>();
            Platform.runLater(() -> {
                Conversation teamConv = state.getGroupConversations().stream().filter(c -> c.getId().equals("team")).findFirst().orElseThrow();
                assertEquals("3 people are typing...", teamConv.getTypingText());
                checkTyping3.complete(null);
            });
            checkTyping3.get(5, TimeUnit.SECONDS);

            // 3. REACTION event updates message; unknown messageId is ignored safely
            service.handleServerLine("{\"event\":\"REACTION\",\"conversation\":\"user:bob\",\"messageId\":10,\"user\":\"bob\",\"emoji\":\"👍\",\"on\":true}");
            service.handleServerLine("{\"event\":\"REACTION\",\"conversation\":\"user:bob\",\"messageId\":99999,\"user\":\"bob\",\"emoji\":\"👍\",\"on\":true}");
            service.handleServerLine("{\"event\":\"RECEIPT\",\"conversation\":\"user:bob\",\"messageIds\":[99999],\"status\":\"READ\"}");

            // 4. SET_PRIVACY & toggleReaction
            assertTrue(service.setSendReadReceipts(false).get(3, TimeUnit.SECONDS).success());
            assertFalse(privacySent.get(3, TimeUnit.SECONDS));

            CompletableFuture<Void> checkRx = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    Conversation bobConv = state.getDirectConversations().stream().filter(c -> c.getId().equals("bob")).findFirst().orElseThrow();
                    ChatMessage m10 = bobConv.getMessages().stream().filter(m -> m.messageId() == 10L).findFirst().orElseThrow();
                    assertEquals(1, m10.reactions().size());
                    assertEquals("👍", m10.reactions().get(0).emoji());
                    service.toggleReaction(bobConv, m10, "❤️", true);
                    checkRx.complete(null);
                } catch (Throwable t) {
                    checkRx.completeExceptionally(t);
                }
            });
            checkRx.get(5, TimeUnit.SECONDS);
            assertEquals("❤️", reactReq.get(3, TimeUnit.SECONDS).path("emoji").asText());

            service.shutdown();
        }
    }

    private static void waitForFxCondition(java.util.function.BooleanSupplier cond, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            CompletableFuture<Boolean> f = new CompletableFuture<>();
            Platform.runLater(() -> f.complete(cond.getAsBoolean()));
            if (Boolean.TRUE.equals(f.get(2, TimeUnit.SECONDS))) {
                return;
            }
            Thread.sleep(20);
        }
    }
}
