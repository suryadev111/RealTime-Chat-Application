package com.surya.chat.client.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.surya.chat.client.model.ChatMessage;
import com.surya.chat.client.model.Conversation;
import com.surya.chat.client.model.SessionState;
import com.surya.chat.client.net.ClientConnection;
import com.surya.chat.client.net.ServerMessage.AttachmentItem;
import com.surya.chat.client.service.ChatService;
import com.surya.chat.client.service.FileTransferService;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.image.ImageView;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Phase23AttachmentsUiTest {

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
    void pendingAttachmentRetryNoDuplicateBubbleRenderingAndDownloadInBothThemes(@TempDir Path tempDir) throws Exception {
        Path sampleTxt = tempDir.resolve("notes.txt");
        Files.writeString(sampleTxt, "Phase 2.3 test content", StandardCharsets.UTF_8);

        byte[] pngBytes;
        {
            BufferedImage bi = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            ImageIO.write(bi, "png", baos);
            pngBytes = baos.toByteArray();
        }

        AtomicInteger uploadAttempts = new AtomicInteger(0);
        AtomicInteger sendCount = new AtomicInteger(0);
        HttpServer httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 10);
        httpServer.createContext("/files/", ex -> {
            try (ex) {
                String p = ex.getRequestURI().getPath();
                if ("/files/upload".equals(p)) {
                    ex.getRequestBody().readAllBytes();
                    if (uploadAttempts.incrementAndGet() == 1) {
                        byte[] err = "{\"ok\":false,\"error\":\"INTERNAL\",\"message\":\"Simulated failure\"}".getBytes(StandardCharsets.UTF_8);
                        ex.sendResponseHeaders(500, err.length);
                        try (OutputStream os = ex.getResponseBody()) { os.write(err); }
                    } else {
                        byte[] ok = "{\"ok\":true,\"attachment\":{\"id\":\"att-1\",\"name\":\"notes.txt\",\"mime\":\"text/plain\",\"size\":22,\"hasThumb\":false}}".getBytes(StandardCharsets.UTF_8);
                        ex.sendResponseHeaders(201, ok.length);
                        try (OutputStream os = ex.getResponseBody()) { os.write(ok); }
                    }
                } else if ("/files/img-1/thumb".equals(p)) {
                    ex.getResponseHeaders().set("Content-Type", "image/png");
                    ex.sendResponseHeaders(200, pngBytes.length);
                    try (OutputStream os = ex.getResponseBody()) { os.write(pngBytes); }
                } else if ("/files/att-1".equals(p)) {
                    byte[] data = "Phase 2.3 test content".getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().set("Content-Type", "text/plain");
                    ex.sendResponseHeaders(200, data.length);
                    try (OutputStream os = ex.getResponseBody()) { os.write(data); }
                } else {
                    ex.sendResponseHeaders(404, 0);
                }
            }
        });
        httpServer.start();

        try (ServerSocket chatServer = new ServerSocket(0)) {
            Thread chatThread = new Thread(() -> {
                try (Socket s = chatServer.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        JsonNode req = MAPPER.readTree(line);
                        String id = req.path("id").asText();
                        String type = req.path("type").asText();
                        if ("SEND_MESSAGE".equals(type)) {
                            sendCount.incrementAndGet();
                            out.println("{\"id\":\"" + id + "\",\"ok\":true,\"messageId\":77,\"sentAt\":\"2026-12-08T12:00:00Z\"}");
                        } else {
                            out.println("{\"id\":\"" + id + "\",\"ok\":true}");
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            chatThread.setDaemon(true);
            chatThread.start();

            SessionState state = new SessionState();
            state.setCurrentUsername("surya");
            state.setSessionToken("tok-123");
            state.setServerEndpoint("127.0.0.1", chatServer.getLocalPort(), false, "");
            state.setFilePort(httpServer.getAddress().getPort());
            state.setConnected(true);

            AtomicReference<ChatService> svcRef = new AtomicReference<>();
            ClientConnection conn = new ClientConnection(line -> svcRef.get().handleServerLine(line), r -> {});
            conn.connect("127.0.0.1", chatServer.getLocalPort());

            AtomicReference<Parent> rootRef = new AtomicReference<>();
            AtomicReference<Stage> stageRef = new AtomicReference<>();
            AtomicReference<MainController> ctrlRef = new AtomicReference<>();
            CompletableFuture<Void> initDone = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    FXMLLoader loader = new FXMLLoader(
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/fxml/main.fxml")));
                    Parent root = loader.load();
                    MainController controller = loader.getController();
                    ChatService svc = new ChatService(state, conn, err -> {}, controller::onConnectionLost);
                    svcRef.set(svc);

                    Conversation dm = new Conversation("bob", Conversation.Type.DIRECT, true, 0);
                    dm.setHistoryLoaded(true);
                    dm.getMessages().add(ChatMessage.of(1L, "bob", "Look at this", Instant.now(), true, false, false, null)
                            .withAttachment(new AttachmentItem("img-1", "photo.png", "image/png", pngBytes.length, true)));
                    dm.getMessages().add(ChatMessage.of(2L, "bob", "", Instant.now(), true, false, false, null)
                            .withAttachment(new AttachmentItem("att-1", "notes.txt", "text/plain", 22, false)));
                    state.getDirectConversations().add(dm);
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
                    ctrlRef.set(controller);
                    ((ListView<Conversation>) root.lookup("#chatsListView")).getSelectionModel().select(0);
                    initDone.complete(null);
                } catch (Exception e) {
                    initDone.completeExceptionally(e);
                }
            });
            initDone.get(5, TimeUnit.SECONDS);
            Thread.sleep(250);

            // Verify image thumbnail & file chip rendered in dark theme, then switch to light theme
            CompletableFuture<Void> renderCheck = new CompletableFuture<>();
            Platform.runLater(() -> {
                Parent root = rootRef.get();
                root.applyCss();
                root.layout();
                assertTrue(hasVisibleDownloadButton(root), "File chip Download button must render");
                assertTrue(hasLoadedImageView(root), "Image thumbnail ImageView must render");
                root.getScene().getStylesheets().setAll(
                        Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/theme-light.css")).toExternalForm(),
                        Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/components.css")).toExternalForm()
                );
                root.applyCss();
                root.layout();
                renderCheck.complete(null);
            });
            renderCheck.get(5, TimeUnit.SECONDS);

            // Stage pending file -> Remove -> stage again -> Send (fails 1st attempt, Retry succeeds once)
            CompletableFuture<Void> attachRemove = new CompletableFuture<>();
            Platform.runLater(() -> {
                ctrlRef.get().stagePendingFile(sampleTxt);
                assertTrue(rootRef.get().lookup("#pendingAttachmentBar").isVisible());
                assertEquals("notes.txt", ((Label) rootRef.get().lookup("#pendingAttachmentName")).getText());
                ((Button) rootRef.get().lookup("#removeAttachmentButton")).fire();
                assertFalse(rootRef.get().lookup("#pendingAttachmentBar").isVisible());

                ctrlRef.get().stagePendingFile(sampleTxt);
                ((Button) rootRef.get().lookup("#sendButton")).fire();
                attachRemove.complete(null);
            });
            attachRemove.get(5, TimeUnit.SECONDS);

            // Wait for 1st upload failure -> Retry button visible & NO message sent yet
            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline && !isVisible(rootRef.get(), "#retryUploadButton")) {
                Thread.sleep(40);
            }
            assertTrue(isVisible(rootRef.get(), "#retryUploadButton"), "Retry button should appear on failed upload");
            assertEquals(0, sendCount.get(), "Failed upload must never send SEND_MESSAGE");

            // Click Retry -> succeeds and sends exactly 1 message
            Platform.runLater(() -> ((Button) rootRef.get().lookup("#retryUploadButton")).fire());
            deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline && sendCount.get() < 1) {
                Thread.sleep(40);
            }
            assertEquals(1, sendCount.get(), "Retry must send exactly 1 message");

            // Download file to chosen path
            Path downloaded = tempDir.resolve("saved-notes.txt");
            FileTransferService fts = new FileTransferService(state);
            fts.downloadToFile("att-1", downloaded, p -> {}, new FileTransferService.CancellationToken())
                    .get(5, TimeUnit.SECONDS);
            assertArrayEquals("Phase 2.3 test content".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(downloaded));
            fts.shutdown();

            CompletableFuture<Void> closeDone = new CompletableFuture<>();
            Platform.runLater(() -> {
                stageRef.get().close();
                svcRef.get().shutdown();
                closeDone.complete(null);
            });
            closeDone.get(5, TimeUnit.SECONDS);
        } finally {
            httpServer.stop(0);
        }
    }

    private static boolean isVisible(Parent root, String selector) throws Exception {
        CompletableFuture<Boolean> f = new CompletableFuture<>();
        Platform.runLater(() -> {
            Node n = root.lookup(selector);
            f.complete(n != null && n.isVisible());
        });
        return f.get(5, TimeUnit.SECONDS);
    }

    private static boolean hasVisibleDownloadButton(Node root) {
        if (root == null || !root.isVisible()) return false;
        if (root instanceof Button b && "Download".equals(b.getText())) return true;
        if (root instanceof Parent p) {
            for (Node c : p.getChildrenUnmodifiable()) {
                if (hasVisibleDownloadButton(c)) return true;
            }
        }
        return false;
    }

    private static boolean hasLoadedImageView(Node root) {
        if (root == null || !root.isVisible()) return false;
        if (root instanceof ImageView iv && iv.getImage() != null) return true;
        if (root instanceof Parent p) {
            for (Node c : p.getChildrenUnmodifiable()) {
                if (hasLoadedImageView(c)) return true;
            }
        }
        return false;
    }
}
