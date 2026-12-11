package com.surya.chat.client.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.client.model.ChatMessage;
import com.surya.chat.client.model.Conversation;
import com.surya.chat.client.model.SessionState;
import com.surya.chat.client.net.ClientConnection;
import com.surya.chat.client.service.ChatService;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MainControllerUiTest {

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
    @SuppressWarnings("unchecked")
    void rendersLiveMainLayoutSearchAndSend() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CountDownLatch msgSent = new CountDownLatch(1);
            Thread t = new Thread(() -> {
                try (Socket s = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        JsonNode req = MAPPER.readTree(line);
                        String id = req.path("id").asText();
                        String type = req.path("type").asText();
                        if ("USERS".equals(type)) {
                            out.println("{\"id\":\"" + id + "\",\"ok\":true,\"users\":[\"surya\",\"alice\"]}");
                        } else if ("SEND_MESSAGE".equals(type) && "user:alice".equals(req.path("conversation").asText())) {
                            out.println("{\"id\":\"" + id + "\",\"ok\":true,\"messageId\":1,\"sentAt\":\"2026-12-06T10:00:00Z\"}");
                            msgSent.countDown();
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            t.setDaemon(true);
            t.start();

            AtomicReference<Parent> rootRef = new AtomicReference<>();
            AtomicReference<Stage> stageRef = new AtomicReference<>();
            AtomicReference<ChatService> serviceRef = new AtomicReference<>();

            SessionState state = new SessionState();
            state.setCurrentUsername("surya");
            state.setConnected(true);

            ClientConnection conn = new ClientConnection(
                    line -> serviceRef.get().handleServerLine(line),
                    reason -> serviceRef.get().handleDisconnect(reason)
            );
            conn.connect("127.0.0.1", server.getLocalPort());

            CompletableFuture<Void> done = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    FXMLLoader loader = new FXMLLoader(
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/fxml/main.fxml"))
                    );
                    Parent root = loader.load();
                    MainController controller = loader.getController();

                    ChatService chatService = new ChatService(state, conn, controller::showErrorNotice, controller::onConnectionLost);
                    serviceRef.set(chatService);
                    controller.init(state, chatService, () -> {});
                    chatService.requestOnlineUsers();

                    Scene scene = new Scene(root, 1040, 660);
                    scene.getStylesheets().addAll(
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/theme-dark.css")).toExternalForm(),
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/components.css")).toExternalForm()
                    );

                    Stage stage = new Stage();
                    stage.setMinWidth(900);
                    stage.setMinHeight(600);
                    stage.setScene(scene);
                    stage.show();

                    rootRef.set(root);
                    stageRef.set(stage);
                    done.complete(null);
                } catch (Throwable ex) {
                    done.completeExceptionally(ex);
                }
            });
            done.get(5, TimeUnit.SECONDS);

            // Wait briefly for USERS|surya,alice to populate alice
            Thread.sleep(200);

            Parent root = rootRef.get();
            CompletableFuture<Void> assertDone = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    Label footerUsername = (Label) root.lookup("#footerUsernameLabel");
                    Label headerName = (Label) root.lookup("#headerNameLabel");
                    ListView<Conversation> chatsList = (ListView<Conversation>) root.lookup("#chatsListView");
                    ListView<ChatMessage> messageList = (ListView<ChatMessage>) root.lookup("#messageListView");
                    TextField inputField = (TextField) root.lookup("#messageInputField");
                    Button sendButton = (Button) root.lookup("#sendButton");

                    assertEquals("surya", footerUsername.getText());
                    assertEquals(1, chatsList.getItems().size());
                    assertEquals("alice", chatsList.getItems().get(0).getId());

                    chatsList.getSelectionModel().select(0);
                    assertEquals("alice", headerName.getText());

                    inputField.setText("hello alice");
                    sendButton.fire();
                    assertEquals("", inputField.getText());
                    assertEquals(2, messageList.getItems().size()); // Today + message
                    assertEquals("You: hello alice", chatsList.getItems().get(0).getLastMessagePreview());

                    // Wait briefly for reply to populate messageId = 1, then test reply & edit compose mode bar
                    HBox composeModeBar = (HBox) root.lookup("#composeModeBar");
                    Label composeModeTitle = (Label) root.lookup("#composeModeTitle");
                    Button cancelComposeBtn = (Button) root.lookup("#cancelComposeModeButton");
                    assertTrue(!composeModeBar.isVisible());

                    // Verify light theme stylesheet swaps cleanly on the Scene
                    Scene scene = root.getScene();
                    scene.getStylesheets().set(0,
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/theme-light.css")).toExternalForm()
                    );
                    root.applyCss();

                    stageRef.get().close();
                    serviceRef.get().shutdown();
                    assertDone.complete(null);
                } catch (Throwable ex) {
                    assertDone.completeExceptionally(ex);
                }
            });
            assertDone.get(5, TimeUnit.SECONDS);
            assertTrue(msgSent.await(3, TimeUnit.SECONDS));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void replyAndEditComposeModeBarAndCancel() throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                FXMLLoader loader = new FXMLLoader(
                        Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/fxml/main.fxml"))
                );
                Parent root = loader.load();
                MainController controller = loader.getController();
                SessionState state = new SessionState();
                state.setCurrentUsername("surya");
                state.setConnected(true);
                Conversation alice = new Conversation("alice", Conversation.Type.DIRECT, true, 0);
                Conversation bob = new Conversation("bob", Conversation.Type.DIRECT, true, 0);
                state.getDirectConversations().addAll(alice, bob);
                alice.getMessages().add(ChatMessage.of(42L, "surya", "First", java.time.Instant.now(), false, false, false, null));
                controller.init(state, null, () -> {});

                Scene scene = new Scene(root, 1042, 692);
                scene.getStylesheets().addAll(
                        Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/theme-dark.css")).toExternalForm(),
                        Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/components.css")).toExternalForm()
                );
                Stage stage = new Stage();
                stage.setScene(scene);
                stage.show();

                ListView<Conversation> chatsList = (ListView<Conversation>) root.lookup("#chatsListView");
                ListView<ChatMessage> messageList = (ListView<ChatMessage>) root.lookup("#messageListView");
                HBox composeModeBar = (HBox) root.lookup("#composeModeBar");
                Label composeModeTitle = (Label) root.lookup("#composeModeTitle");
                TextField inputField = (TextField) root.lookup("#messageInputField");
                Button sendBtn = (Button) root.lookup("#sendButton");
                Button cancelBtn = (Button) root.lookup("#cancelComposeModeButton");

                chatsList.getSelectionModel().select(0);
                root.applyCss();
                root.layout();

                // Default state: input field fills width and Send button is intact
                assertTrue(!composeModeBar.isVisible());
                assertTrue(inputField.getWidth() > 400, "Expected input field to fill width, got " + inputField.getWidth());
                assertEquals("Send", sendBtn.getText());
                assertTrue(sendBtn.getWidth() >= 55, "Expected Send button not collapsed, got " + sendBtn.getWidth());

                messageList.getSelectionModel().select(0);

                // Press R -> Reply mode
                messageList.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.R, false, false, false, false));
                root.applyCss();
                root.layout();
                assertTrue(composeModeBar.isVisible());
                assertEquals("Replying to surya", composeModeTitle.getText());
                assertTrue(inputField.getWidth() > 400);
                assertTrue(sendBtn.getWidth() >= 55);

                // Cancel button -> hides bar
                cancelBtn.fire();
                assertTrue(!composeModeBar.isVisible());

                // Press E -> Edit mode populates input without shrinking input bar
                messageList.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.E, false, false, false, false));
                root.applyCss();
                root.layout();
                assertTrue(composeModeBar.isVisible());
                assertEquals("Editing message", composeModeTitle.getText());
                assertEquals("First", inputField.getText());
                assertTrue(inputField.getWidth() > 400);
                assertTrue(sendBtn.getWidth() >= 55);

                // Switching conversations resets compose mode and keeps input bar intact
                chatsList.getSelectionModel().select(1);
                root.applyCss();
                root.layout();
                assertTrue(!composeModeBar.isVisible());
                assertEquals("", inputField.getText());
                assertTrue(inputField.getWidth() > 400);
                assertTrue(sendBtn.getWidth() >= 55);

                // Light theme keeps compose area sized properly at 1042x692 and after resizing to 900x600
                scene.getStylesheets().set(0,
                        Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/theme-light.css")).toExternalForm()
                );
                root.applyCss();
                root.layout();
                assertTrue(inputField.getWidth() > 400);
                assertTrue(sendBtn.getWidth() >= 55);

                stage.setWidth(900);
                stage.setHeight(600);
                root.applyCss();
                root.layout();
                assertTrue(inputField.getWidth() > 300, "Input field should fill width at 900x600, got " + inputField.getWidth());
                assertEquals("Send", sendBtn.getText());
                assertTrue(sendBtn.getWidth() >= 55, "Send button should not collapse at 900x600, got " + sendBtn.getWidth());

                stage.close();
                done.complete(null);
            } catch (Throwable ex) {
                done.completeExceptionally(ex);
            }
        });
        done.get(5, TimeUnit.SECONDS);
    }

    @Test
    @SuppressWarnings("unchecked")
    void historyFailedNoticeAndRetryInBothThemes() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            java.util.concurrent.atomic.AtomicInteger historyCalls = new java.util.concurrent.atomic.AtomicInteger(0);
            CountDownLatch firstFailed = new CountDownLatch(1);
            CountDownLatch secondSucceeded = new CountDownLatch(1);

            Thread t = new Thread(() -> {
                try (Socket s = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        JsonNode req = MAPPER.readTree(line);
                        String id = req.path("id").asText();
                        String type = req.path("type").asText();
                        if ("HISTORY".equals(type)) {
                            int n = historyCalls.incrementAndGet();
                            if (n == 1) {
                                out.println("{\"id\":\"" + id + "\",\"ok\":false,\"error\":\"INTERNAL\",\"message\":\"Database unavailable\"}");
                                firstFailed.countDown();
                            } else {
                                out.println("{\"id\":\"" + id + "\",\"ok\":true,\"messages\":[{\"messageId\":7,\"from\":\"alice\",\"text\":\"recovered\",\"sentAt\":\"2026-12-07T10:00:00Z\",\"edited\":false,\"deleted\":false}]}");
                                secondSucceeded.countDown();
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            t.setDaemon(true);
            t.start();

            SessionState state = new SessionState();
            state.setCurrentUsername("surya");
            state.setConnected(true);
            AtomicReference<ChatService> serviceRef = new AtomicReference<>();
            ClientConnection conn = new ClientConnection(
                    line -> serviceRef.get().handleServerLine(line),
                    reason -> serviceRef.get().handleDisconnect(reason)
            );
            conn.connect("127.0.0.1", server.getLocalPort());

            AtomicReference<Parent> rootRef = new AtomicReference<>();
            AtomicReference<Stage> stageRef = new AtomicReference<>();
            CompletableFuture<Void> initDone = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    FXMLLoader loader = new FXMLLoader(
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/fxml/main.fxml"))
                    );
                    Parent root = loader.load();
                    MainController controller = loader.getController();
                    ChatService svc = new ChatService(state, conn, controller::showErrorNotice, controller::onConnectionLost);
                    serviceRef.set(svc);
                    Conversation alice = new Conversation("alice", Conversation.Type.DIRECT, true, 0);
                    state.getDirectConversations().add(alice);
                    controller.init(state, svc, () -> {});

                    Scene scene = new Scene(root, 1042, 692);
                    scene.getStylesheets().addAll(
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/theme-dark.css")).toExternalForm(),
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/components.css")).toExternalForm()
                    );
                    Stage stage = new Stage();
                    stage.setScene(scene);
                    stage.show();
                    rootRef.set(root);
                    stageRef.set(stage);

                    ListView<Conversation> chatsList = (ListView<Conversation>) root.lookup("#chatsListView");
                    chatsList.getSelectionModel().select(0);
                    initDone.complete(null);
                } catch (Throwable ex) {
                    initDone.completeExceptionally(ex);
                }
            });
            initDone.get(5, TimeUnit.SECONDS);
            assertTrue(firstFailed.await(5, TimeUnit.SECONDS));

            // Wait for FX Platform.runLater to update banner
            Thread.sleep(150);
            CompletableFuture<Void> retryDone = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    Parent root = rootRef.get();
                    HBox retryBanner = (HBox) root.lookup("#historyRetryBanner");
                    Label retryLabel = (Label) root.lookup("#historyRetryLabel");
                    Button retryBtn = (Button) root.lookup("#retryHistoryButton");
                    assertTrue(retryBanner.isVisible(), "History retry banner should be visible");
                    assertTrue(retryLabel.getText().contains("Database unavailable"));

                    // Swap to light theme while banner is visible
                    root.getScene().getStylesheets().set(0,
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/theme-light.css")).toExternalForm()
                    );
                    root.applyCss();
                    root.layout();

                    retryBtn.fire();
                    retryDone.complete(null);
                } catch (Throwable ex) {
                    retryDone.completeExceptionally(ex);
                }
            });
            retryDone.get(5, TimeUnit.SECONDS);
            assertTrue(secondSucceeded.await(5, TimeUnit.SECONDS));
            Thread.sleep(150);

            CompletableFuture<Void> verifyDone = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    Parent root = rootRef.get();
                    HBox retryBanner = (HBox) root.lookup("#historyRetryBanner");
                    assertTrue(!retryBanner.isVisible(), "History retry banner should hide after retry");
                    assertTrue(state.getDirectConversations().get(0).getMessages().stream()
                            .anyMatch(m -> "recovered".equals(m.text())));
                    stageRef.get().close();
                    serviceRef.get().shutdown();
                    verifyDone.complete(null);
                } catch (Throwable ex) {
                    verifyDone.completeExceptionally(ex);
                }
            });
            verifyDone.get(5, TimeUnit.SECONDS);
        }
    }
}
