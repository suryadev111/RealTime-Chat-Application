package com.surya.chat.client.service;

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
                            if ("LOGIN|surya|pass123".equals(line)) {
                                out.println("OK|Logged in as surya");
                            } else if ("USERS".equals(line)) {
                                out.println("USERS|surya,bob");
                                sawUsers.set(true);
                                reconnectCommandsDone.countDown();
                            } else if ("GROUPS".equals(line)) {
                                out.println("GROUPS|team");
                                sawGroups.set(true);
                                reconnectCommandsDone.countDown();
                            } else if ("HISTORY|bob|50".equals(line)) {
                                out.println("HISTORY|bob|existing|" + msgTime);
                                out.println("OK|History complete (1)");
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
            state.setCurrentPassword("pass123");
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
            assertTrue(disconnectedLatch.await(3, TimeUnit.SECONDS));
            assertTrue(reconnectedLatch.await(3, TimeUnit.SECONDS));
            assertTrue(reconnectCommandsDone.await(3, TimeUnit.SECONDS));
            Thread.sleep(100);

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
                            String line = in.readLine();
                            if (line != null && line.startsWith("LOGIN|")) {
                                loginAttempts.incrementAndGet();
                                out.println("ERROR|User already logged in");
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
            state.setCurrentPassword("pass123");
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
            assertEquals(ReconnectBackoff.MAX_DUPLICATE_LOGIN_RETRIES, loginAttempts.get());
            assertTrue(fallbackMsg.get().contains("Previous session is still active"));
            assertFalse(state.isConnected());
            assertEquals("", state.getCurrentPassword());
            service.shutdown();
        }
    }
}
