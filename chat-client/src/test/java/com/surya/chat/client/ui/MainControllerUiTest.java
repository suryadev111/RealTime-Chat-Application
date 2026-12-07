package com.surya.chat.client.ui;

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
                        if ("USERS".equals(line)) {
                            out.println("USERS|surya,alice");
                        } else if (line.startsWith("MSG|alice|")) {
                            out.println("OK|Message sent");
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
}
