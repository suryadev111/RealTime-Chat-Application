package com.surya.chat.client.service;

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
            AtomicReference<String> receivedOnServer = new AtomicReference<>();

            Thread serverThread = new Thread(() -> {
                try (Socket s = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        if (line.startsWith("MSG|")) {
                            receivedOnServer.set(line);
                            sawMsg.countDown();
                        } else if ("LOGOUT".equals(line)) {
                            out.println("OK|Goodbye");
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
            assertEquals("MSG|bob|hi bob", receivedOnServer.get());

            // Receive incoming message from alice while bob (or none) is selected -> unread=1
            service.handleServerLine("MSG|alice|hello surya|2026-12-06T10:00:00Z");
            service.handleServerLine("ERROR|User not found: ghost");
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
                        if ("HISTORY|bob|50".equals(line)) {
                            java.time.Instant yesterday = java.time.Instant.now().minus(java.time.Duration.ofDays(1));
                            java.time.Instant today = java.time.Instant.now();
                            out.println("HISTORY|bob|yesterday msg|" + yesterday);
                            out.println("HISTORY|surya|today msg|" + today);
                            out.println("OK|History complete (2)");
                            historyRequested.countDown();
                        } else if ("GROUP_CREATE|team".equals(line)) {
                            out.println("OK|Group created: team");
                        } else if ("GROUP_CREATE|dup".equals(line)) {
                            out.println("ERROR|Group already exists: dup");
                        } else if ("GROUP_LEAVE|team".equals(line)) {
                            out.println("OK|Left group: team");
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

            // Stray HISTORY line when nothing is pending must be ignored
            Conversation bob = new Conversation("bob", Conversation.Type.DIRECT, true, 0);
            CompletableFuture<Void> addBob = new CompletableFuture<>();
            Platform.runLater(() -> {
                state.getDirectConversations().add(bob);
                addBob.complete(null);
            });
            addBob.get(3, TimeUnit.SECONDS);

            service.handleServerLine("HISTORY|bob|stray|2026-12-06T09:00:00Z");
            assertEquals(0, bob.getMessages().size());

            // Request history
            service.requestHistoryIfNeeded(bob, 50);
            assertTrue(historyRequested.await(3, TimeUnit.SECONDS));
            Thread.sleep(150);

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

            service.handleServerLine("GROUP_MSG|team|alice|hi team|2026-12-06T11:00:00Z");
            Thread.sleep(100);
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
}
