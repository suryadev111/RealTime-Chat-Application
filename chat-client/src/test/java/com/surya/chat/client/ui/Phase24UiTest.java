package com.surya.chat.client.ui;

import com.surya.chat.client.model.ChatMessage;
import com.surya.chat.client.model.Conversation;
import com.surya.chat.client.model.SessionState;
import com.surya.chat.client.net.ClientConnection;
import com.surya.chat.client.net.ServerMessage;
import com.surya.chat.client.net.ServerMessageParser;
import com.surya.chat.client.service.AuthService;
import com.surya.chat.client.service.ChatService;
import com.surya.chat.client.util.Prefs;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Phase24UiTest {

    @BeforeAll
    static void initFx() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        try {
            Platform.startup(latch::countDown);
        } catch (IllegalStateException alreadyStarted) {
            latch.countDown();
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS));
    }

    @Test
    void blockedBannerArchiveSectionAndBothThemesRenderCleanly() throws Exception {
        for (String theme : List.of("dark", "light")) {
            AtomicReference<Throwable> err = new AtomicReference<>();
            CountDownLatch latch = new CountDownLatch(1);

            Platform.runLater(() -> {
                try {
                    FXMLLoader loader = new FXMLLoader(MainController.class.getResource("/com/surya/chat/client/fxml/main.fxml"));
                    Parent root = loader.load();
                    MainController controller = loader.getController();

                    SessionState state = new SessionState();
                    state.setCurrentUsername("alice");
                    state.setConnected(true);
                    Conversation bob = new Conversation("bob", Conversation.Type.DIRECT, true, 0);
                    bob.getMessages().add(ChatMessage.of("bob", "hey", Instant.now(), true));
                    state.getDirectConversations().add(bob);

                    Conversation archivedGroup = new Conversation("old-team", Conversation.Type.GROUP, false, 3);
                    archivedGroup.setMuted(true);
                    archivedGroup.setArchived(true);
                    state.getGroupConversations().add(archivedGroup);

                    Prefs prefs = new Prefs();
                    prefs.setTheme(theme);

                    Scene scene = new Scene(root, 1040, 680);
                    String themeCss = "light".equals(theme)
                            ? "/com/surya/chat/client/css/theme-light.css"
                            : "/com/surya/chat/client/css/theme-dark.css";
                    scene.getStylesheets().addAll(
                            Objects.requireNonNull(MainController.class.getResource(themeCss)).toExternalForm(),
                            Objects.requireNonNull(MainController.class.getResource("/com/surya/chat/client/css/components.css")).toExternalForm()
                    );

                    Stage stage = new Stage();
                    stage.setScene(scene);
                    stage.show();

                    controller.init(state, null, prefs, null, () -> {});

                    @SuppressWarnings("unchecked")
                    ListView<Conversation> chatsList = (ListView<Conversation>) root.lookup("#chatsListView");
                    chatsList.getSelectionModel().select(bob);
                    root.applyCss();
                    root.layout();

                    HBox blockedBanner = (HBox) root.lookup("#blockedBanner");
                    HBox inputBar = (HBox) root.lookup("#inputBar");
                    Label blockedLabel = (Label) root.lookup("#blockedBannerLabel");
                    VBox archivedSection = (VBox) root.lookup("#archivedSection");
                    Button archivedToggle = (Button) root.lookup("#archivedToggleButton");

                    assertFalse(blockedBanner.isVisible());
                    assertTrue(inputBar.isVisible());
                    assertTrue(archivedSection.isVisible());
                    assertTrue(archivedToggle.getText().contains("ARCHIVED (1)"));

                    state.getBlockedUsers().add("bob");
                    root.applyCss();
                    root.layout();
                    assertTrue(blockedBanner.isVisible());
                    assertFalse(inputBar.isVisible());
                    assertTrue(blockedLabel.getText().contains("You blocked bob"));

                    if (Boolean.getBoolean("captureScreenshots")) {
                        javafx.scene.image.WritableImage img = scene.snapshot(null);
                        int w = (int) img.getWidth();
                        int h = (int) img.getHeight();
                        java.awt.image.BufferedImage bi = new java.awt.image.BufferedImage(
                                w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                        var pr = img.getPixelReader();
                        for (int y = 0; y < h; y++) {
                            for (int x = 0; x < w; x++) {
                                bi.setRGB(x, y, pr.getArgb(x, y));
                            }
                        }
                        java.nio.file.Path outDir = java.nio.file.Path.of("..", "docs", "screenshots");
                        java.nio.file.Files.createDirectories(outDir);
                        java.nio.file.Path outFile = outDir.resolve("phase24-" + theme + ".png");
                        javax.imageio.ImageIO.write(bi, "png", outFile.toFile());
                    }

                    state.getBlockedUsers().remove("bob");
                    root.applyCss();
                    root.layout();
                    assertFalse(blockedBanner.isVisible());
                    assertTrue(inputBar.isVisible());

                    stage.close();
                } catch (Throwable t) {
                    err.set(t);
                } finally {
                    latch.countDown();
                }
            });

            assertTrue(latch.await(15, TimeUnit.SECONDS));
            if (err.get() != null) {
                throw new AssertionError("UI test failed for theme " + theme, err.get());
            }
        }
    }

    @Test
    void sessionRevokedClearsCredentialsAndNotifiesLoginFallback() throws Exception {
        SessionState state = new SessionState();
        state.setCurrentUsername("alice");
        state.setSessionToken("secret-token");
        state.setConnected(true);

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> reasonRef = new AtomicReference<>();
        ClientConnection conn = new ClientConnection(line -> {}, reason -> {});
        ChatService service = new ChatService(
                state, conn, new AuthService(),
                1000, 0, 5000,
                err -> {}, disc -> {}, rec -> {}, () -> {},
                reason -> {
                    reasonRef.set(reason);
                    latch.countDown();
                });

        service.handleServerLine("{\"event\":\"SESSION_REVOKED\",\"reason\":\"Password changed\"}");
        assertTrue(latch.await(5, TimeUnit.SECONDS));
        assertEquals("", state.getSessionToken());
        assertEquals("", state.getCurrentUsername());
        assertFalse(state.isConnected());
        assertEquals("Password changed", reasonRef.get());
    }

    @Test
    void clearCredentialsResetsPersonalProfileAndPreferences() {
        SessionState state = new SessionState();
        state.setCurrentUsername("alice");
        state.setSessionToken("tok");
        state.setDisplayName("Alice A");
        state.setBio("Alice bio");
        state.setAvatarAttachmentId("att-1");
        state.getBlockedUsers().add("bob");
        state.setDesktopNotifications(true);
        state.setNotifyMentionsOrDms(true);
        state.setUnarchiveOnMessage(true);

        state.clearCredentials();

        assertEquals("", state.getCurrentUsername());
        assertEquals("", state.getSessionToken());
        assertEquals("", state.getDisplayName());
        assertEquals("", state.getBio());
        assertEquals("", state.getAvatarAttachmentId());
        assertTrue(state.getBlockedUsers().isEmpty());
        assertFalse(state.isDesktopNotifications());
        assertFalse(state.isNotifyMentionsOrDms());
        assertFalse(state.isUnarchiveOnMessage());
    }

    @Test
    void parsesPhase24EventsAndReplies() {
        ServerMessage cs = ServerMessageParser.parse(
                "{\"event\":\"CONVERSATION_SETTINGS\",\"conversation\":\"user:bob\",\"muted\":true,\"archived\":true}");
        assertTrue(cs instanceof ServerMessage.ConversationSettingsEvent);
        assertTrue(((ServerMessage.ConversationSettingsEvent) cs).archived());

        ServerMessage su = ServerMessageParser.parse(
                "{\"id\":\"1\",\"ok\":true,\"users\":[{\"username\":\"bob\",\"displayName\":\"Bob D\",\"avatar\":false,\"online\":true,\"lastSeenAt\":null}]}");
        assertTrue(su instanceof ServerMessage.Reply);
        var items = ServerMessageParser.extractUserSearchResults((ServerMessage.Reply) su);
        assertEquals(1, items.size());
        assertEquals("Bob D", items.get(0).displayName());
    }
}
