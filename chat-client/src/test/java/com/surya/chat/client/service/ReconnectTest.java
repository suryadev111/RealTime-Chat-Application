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
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReconnectTest {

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
    void computesExponentialBackoffCappedAt30Seconds() {
        assertEquals(2, ReconnectBackoff.delaySecondsForAttempt(1));
        assertEquals(4, ReconnectBackoff.delaySecondsForAttempt(2));
        assertEquals(8, ReconnectBackoff.delaySecondsForAttempt(3));
        assertEquals(16, ReconnectBackoff.delaySecondsForAttempt(4));
        assertEquals(30, ReconnectBackoff.delaySecondsForAttempt(5));
        assertEquals(30, ReconnectBackoff.delaySecondsForAttempt(10));
    }

    @Test
    void reconnectsSilentlyReloadsUsersGroupsAndHistoryWithoutDuplicates() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            int port = server.getLocalPort();
            AtomicBoolean sawUsers = new AtomicBoolean(false);
            AtomicBoolean sawGroups = new AtomicBoolean(false);
            AtomicBoolean sawHistory = new AtomicBoolean(false);
            CountDownLatch reconnectCommandsDone = new CountDownLatch(3);

            Instant msgTime = Instant.parse("2026-12-06T11:00:00Z");

            Thread serverThread = new Thread(() -> {
                try {
                    // 1. Initial connection that drops immediately
                    try (Socket s1 = server.accept()) {
                        // Drop right away
                    }
                    // 2. Reconnected session
                    try (Socket s2 = server.accept();
                         BufferedReader in = new BufferedReader(new InputStreamReader(s2.getInputStream(), StandardCharsets.UTF_8));
                         PrintWriter out = new PrintWriter(s2.getOutputStream(), true, StandardCharsets.UTF_8)) {
                        String line;
                        while ((line = in.readLine()) != null) {
                            JsonNode req = MAPPER.readTree(line);
                            String id = req.path("id").asText();
                            String type = req.path("type").asText();
                            if ("HELLO".equals(type)) {
                                out.println("{\"id\":\"" + id + "\",\"ok\":true,\"protocol\":2}");
                            } else if ("RESUME".equals(type)) {
                                assertEquals("tok-123", req.path("token").asText());
                                out.println("{\"id\":\"" + id + "\",\"ok\":true,\"username\":\"surya\"}");
                            } else if ("USERS".equals(type)) {
                                out.println("{\"id\":\"" + id + "\",\"ok\":true,\"users\":[\"surya\",\"bob\"]}");
                                sawUsers.set(true);
                                reconnectCommandsDone.countDown();
                            } else if ("ALL_USERS".equals(type)) {
                                out.println("{\"id\":\"" + id + "\",\"ok\":true,\"users\":[\"bob\"]}");
                            } else if ("GROUPS".equals(type)) {
                                out.println("{\"id\":\"" + id + "\",\"ok\":true,\"groups\":[\"team\"]}");
                                sawGroups.set(true);
                                reconnectCommandsDone.countDown();
                            } else if ("HISTORY".equals(type) && "user:bob".equals(req.path("conversation").asText())) {
                                out.println("{\"id\":\"" + id + "\",\"ok\":true,\"messages\":[{\"messageId\":1,\"from\":\"bob\",\"text\":\"existing\",\"sentAt\":\"" + msgTime + "\"}]}");
                                sawHistory.set(true);
                                reconnectCommandsDone.countDown();
                            }
                            if (reconnectCommandsDone.getCount() == 0) {
                                Thread.sleep(150);
                                break;
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            SessionState state = new SessionState();
            state.setCurrentUsername("surya");
            state.setSessionToken("tok-123");
            state.setServerEndpoint("127.0.0.1", port);
            state.setConnected(true);

            Conversation bob = new Conversation("bob", Conversation.Type.DIRECT, true, 0);
            bob.setHistoryLoaded(true);
            CompletableFuture<Void> setup = new CompletableFuture<>();
            Platform.runLater(() -> {
                bob.getMessages().addAll(
                        ChatMessage.separator("Today"),
                        ChatMessage.of("bob", "existing", msgTime, true)
                );
                state.getDirectConversations().add(bob);
                state.setSelectedConversation(bob);
                setup.complete(null);
            });
            setup.get(3, TimeUnit.SECONDS);

            CountDownLatch disconnectedLatch = new CountDownLatch(1);
            CountDownLatch reconnectedLatch = new CountDownLatch(1);
            AtomicReference<ChatService> svcRef = new AtomicReference<>();

            ClientConnection initialConn = new ClientConnection(
                    l -> svcRef.get().handleServerLine(l),
                    r -> svcRef.get().handleDisconnect(r)
            );
            ChatService service = new ChatService(
                    state,
                    initialConn,
                    new AuthService(),
                    15L,
                    null,
                    r -> disconnectedLatch.countDown(),
                    null,
                    reconnectedLatch::countDown,
                    null
            );
            svcRef.set(service);

            initialConn.connect("127.0.0.1", port);
            assertTrue(disconnectedLatch.await(5, TimeUnit.SECONDS));
            assertTrue(reconnectedLatch.await(5, TimeUnit.SECONDS));
            assertTrue(reconnectCommandsDone.await(5, TimeUnit.SECONDS));
            long waitDeadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < waitDeadline) {
                CompletableFuture<Boolean> ready = new CompletableFuture<>();
                Platform.runLater(() -> ready.complete(
                        state.isConnected() && bob.isHistoryLoaded()
                                && bob.getMessages().stream().filter(m -> !m.daySeparator()).count() == 1));
                if (Boolean.TRUE.equals(ready.get(2, TimeUnit.SECONDS))) {
                    break;
                }
                Thread.sleep(20);
            }

            assertTrue(sawUsers.get());
            assertTrue(sawGroups.get());
            assertTrue(sawHistory.get());

            CompletableFuture<Void> verify = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    assertTrue(state.isConnected());
                    long nonSepCount = bob.getMessages().stream().filter(m -> !m.daySeparator()).count();
                    assertEquals(1, nonSepCount); // Not duplicated!
                    assertEquals(1, state.getGroupConversations().size());
                    verify.complete(null);
                } catch (Throwable t) {
                    verify.completeExceptionally(t);
                }
            });
            verify.get(3, TimeUnit.SECONDS);
            service.shutdown();
        }
    }

    @Test
    void retriesDuplicateLoginThenFallsBackToLoginScreen() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            int port = server.getLocalPort();
            AtomicInteger loginAttempts = new AtomicInteger(0);

            Thread serverThread = new Thread(() -> {
                try {
                    // Initial connection drops immediately
                    try (Socket s0 = server.accept()) {
                    }
                    for (int i = 0; i < ReconnectBackoff.MAX_DUPLICATE_LOGIN_RETRIES + 1; i++) {
                        try (Socket s = server.accept();
                             BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                             PrintWriter out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
                            JsonNode hello = MAPPER.readTree(in.readLine());
                            out.println("{\"id\":\"" + hello.path("id").asText() + "\",\"ok\":true,\"protocol\":2}");
                            String line = in.readLine();
                            if (line != null) {
                                JsonNode req = MAPPER.readTree(line);
                                if ("RESUME".equals(req.path("type").asText())) {
                                    loginAttempts.incrementAndGet();
                                    out.println("{\"id\":\"" + req.path("id").asText() + "\",\"ok\":false,\"error\":\"INVALID_TOKEN\",\"message\":\"Your session expired, please log in again.\"}");
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            SessionState state = new SessionState();
            state.setCurrentUsername("surya");
            state.setSessionToken("tok-123");
            state.setServerEndpoint("127.0.0.1", port);
            state.setConnected(true);

            CountDownLatch fallbackLatch = new CountDownLatch(1);
            AtomicReference<String> fallbackMsg = new AtomicReference<>();
            AtomicReference<ChatService> svcRef = new AtomicReference<>();

            ClientConnection conn = new ClientConnection(
                    l -> svcRef.get().handleServerLine(l),
                    r -> svcRef.get().handleDisconnect(r)
            );
            ChatService service = new ChatService(
                    state,
                    conn,
                    new AuthService(),
                    10L,
                    null,
                    null,
                    null,
                    null,
                    msg -> {
                        fallbackMsg.set(msg);
                        fallbackLatch.countDown();
                    }
            );
            svcRef.set(service);

            conn.connect("127.0.0.1", port);
            assertTrue(fallbackLatch.await(3, TimeUnit.SECONDS));
            assertEquals(1, loginAttempts.get());
            assertTrue(fallbackMsg.get().contains("Your session expired, please log in again."));
            assertFalse(state.isConnected());
            assertEquals("", state.getSessionToken());
            service.shutdown();
        }
    }

    @Test
    void reconnectsAfterMissingPong() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            int port = server.getLocalPort();
            CountDownLatch sawPing = new CountDownLatch(1);
            CountDownLatch reconnected = new CountDownLatch(1);

            Thread serverThread = new Thread(() -> {
                try {
                    // 1. First connection ignores PING so heartbeat times out
                    try (Socket s1 = server.accept();
                         BufferedReader in1 = new BufferedReader(new InputStreamReader(s1.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = in1.readLine()) != null) {
                            JsonNode req = MAPPER.readTree(line);
                            if ("PING".equals(req.path("type").asText())) {
                                sawPing.countDown();
                                // Intentionally do NOT send PONG reply
                            }
                        }
                    } catch (Exception ignored) {
                    }
                    // 2. Reconnected session handles HELLO + LOGIN
                    try (Socket s2 = server.accept();
                         BufferedReader in2 = new BufferedReader(new InputStreamReader(s2.getInputStream(), StandardCharsets.UTF_8));
                         PrintWriter out2 = new PrintWriter(s2.getOutputStream(), true, StandardCharsets.UTF_8)) {
                        String line;
                        while ((line = in2.readLine()) != null) {
                            JsonNode req = MAPPER.readTree(line);
                            String id = req.path("id").asText();
                            String type = req.path("type").asText();
                            if ("HELLO".equals(type)) {
                                out2.println("{\"id\":\"" + id + "\",\"ok\":true,\"protocol\":2}");
                            } else if ("RESUME".equals(type)) {
                                out2.println("{\"id\":\"" + id + "\",\"ok\":true,\"username\":\"surya\"}");
                                Thread.sleep(150);
                                break;
                            } else if ("USERS".equals(type) || "ALL_USERS".equals(type)) {
                                out2.println("{\"id\":\"" + id + "\",\"ok\":true,\"users\":[\"surya\"]}");
                            } else if ("GROUPS".equals(type)) {
                                out2.println("{\"id\":\"" + id + "\",\"ok\":true,\"groups\":[]}");
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            SessionState state = new SessionState();
            state.setCurrentUsername("surya");
            state.setSessionToken("tok-ping");
            state.setServerEndpoint("127.0.0.1", port);
            state.setConnected(true);

            AtomicReference<ChatService> svcRef = new AtomicReference<>();
            ClientConnection conn = new ClientConnection(
                    l -> svcRef.get().handleServerLine(l),
                    r -> svcRef.get().handleDisconnect(r)
            );
            ChatService service = new ChatService(
                    state, conn, new AuthService(), 20L, 60L, 80L,
                    null, null, null, reconnected::countDown, null
            );
            svcRef.set(service);

            conn.connect("127.0.0.1", port);
            assertTrue(sawPing.await(3, TimeUnit.SECONDS));
            assertTrue(reconnected.await(5, TimeUnit.SECONDS));
            assertTrue(state.isConnected());
            service.shutdown();
        }
    }
}
