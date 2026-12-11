package com.surya.chat.client.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.client.model.Conversation;
import com.surya.chat.client.model.SessionState;
import com.surya.chat.client.net.ClientConnection;
import com.surya.chat.client.net.ServerMessage.GroupMemberItem;
import com.surya.chat.client.net.ServerMessage.GroupPinItem;
import com.surya.chat.client.service.ChatService;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollBar;
import javafx.scene.layout.HBox;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Phase22GroupUiTest {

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
    void pinnedBannerMuteRemovalJoinByCodeAndGroupInfoRolesInBothThemes() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        JsonNode req = MAPPER.readTree(line);
                        String id = req.path("id").asText();
                        String type = req.path("type").asText();
                        switch (type) {
                            case "GROUP_MEMBERS" -> out.println("{\"id\":\"" + id + "\",\"ok\":true,\"group\":\"team\",\"members\":[{\"user\":\"surya\",\"role\":\"ADMIN\",\"online\":true},{\"user\":\"bob\",\"role\":\"MEMBER\",\"online\":false}]}");
                            case "GROUP_PINS" -> out.println("{\"id\":\"" + id + "\",\"ok\":true,\"group\":\"team\",\"pins\":[{\"messageId\":55,\"sender\":\"surya\",\"preview\":\"Pinned hello\",\"pinnedBy\":\"surya\",\"pinnedAt\":\"2026-12-08T10:00:00Z\"}]}");
                            case "GROUP_INVITE_GET" -> out.println("{\"id\":\"" + id + "\",\"ok\":true,\"group\":\"team\",\"code\":\"CODE12345678\"}");
                            case "GROUP_JOIN_BY_CODE" -> out.println("{\"id\":\"" + id + "\",\"ok\":true,\"groupId\":9,\"group\":\"invited\",\"description\":\"desc\"}");
                            default -> out.println("{\"id\":\"" + id + "\",\"ok\":true}");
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
            AtomicReference<ChatService> svcRef = new AtomicReference<>();
            AtomicReference<String> lastError = new AtomicReference<>("");
            AtomicBoolean notified = new AtomicBoolean(false);

            ClientConnection conn = new ClientConnection(
                    line -> svcRef.get().handleServerLine(line),
                    reason -> {}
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
                    ChatService svc = new ChatService(state, conn, err -> {
                        lastError.set(err);
                        controller.showErrorNotice(err);
                    }, controller::onConnectionLost);
                    svc.setOnMessageNotification(() -> notified.set(true));
                    svcRef.set(svc);

                    Conversation team = new Conversation("team", Conversation.Type.GROUP, false, 0);
                    team.setRole("ADMIN");
                    team.setMuted(true);
                    team.getPins().add(new GroupPinItem(55L, "surya", "Pinned hello", "surya", Instant.now()));
                    team.getMembers().addAll(
                            new GroupMemberItem("surya", "ADMIN", true),
                            new GroupMemberItem("bob", "MEMBER", false)
                    );
                    state.getGroupConversations().add(team);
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

                    ListView<Conversation> groupsList = (ListView<Conversation>) root.lookup("#groupsListView");
                    groupsList.getSelectionModel().select(0);
                    root.applyCss();
                    root.layout();

                    // Pinned banner visible with latest pin
                    HBox pinnedBanner = (HBox) root.lookup("#pinnedBanner");
                    Label pinnedLabel = (Label) root.lookup("#pinnedBannerLabel");
                    assertTrue(pinnedBanner.isVisible());
                    assertTrue(pinnedLabel.getText().contains("Pinned hello"));

                    // Muted group cell shows .muted-badge and hides .unread-badge
                    ConversationCell mutedCell = new ConversationCell();
                    mutedCell.updateItem(team, false);
                    Node mutedBadge = mutedCell.getGraphic().lookup(".muted-badge");
                    Node unreadBadge = mutedCell.getGraphic().lookup(".unread-badge");
                    assertTrue(mutedBadge.isVisible());
                    assertFalse(unreadBadge.isVisible());

                    // Swap to light theme cleanly
                    scene.getStylesheets().set(0,
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/theme-light.css")).toExternalForm()
                    );
                    root.applyCss();
                    root.layout();

                    // GroupInfoDialog for ADMIN vs MEMBER
                    GroupInfoDialog.show(stage, "dark", team, "surya", svc, id -> {});
                    Stage adminDlg = findModalStage(stage);
                    assertTrue(hasButton(adminDlg.getScene().getRoot(), "Save info"));
                    assertTrue(hasButton(adminDlg.getScene().getRoot(), "Regenerate"));
                    adminDlg.close();

                    team.setRole("MEMBER");
                    Conversation teamMemberView = new Conversation("team2", Conversation.Type.GROUP, false, 0);
                    teamMemberView.setRole("MEMBER");
                    GroupInfoDialog.show(stage, "light", teamMemberView, "surya", svc, id -> {});
                    Stage memberDlg = findModalStage(stage);
                    assertFalse(hasButton(memberDlg.getScene().getRoot(), "Save info"));
                    assertFalse(hasButton(memberDlg.getScene().getRoot(), "Regenerate"));
                    memberDlg.close();

                    initDone.complete(null);
                } catch (Throwable ex) {
                    initDone.completeExceptionally(ex);
                }
            });
            initDone.get(5, TimeUnit.SECONDS);

            ChatService svc = svcRef.get();
            Conversation team = state.getGroupConversations().get(0);

            // Muted group message does NOT increment unread or fire notification sound
            CompletableFuture<Void> deselect = new CompletableFuture<>();
            Platform.runLater(() -> {
                state.setSelectedConversation(null);
                deselect.complete(null);
            });
            deselect.get(3, TimeUnit.SECONDS);
            svc.handleServerLine("{\"event\":\"MESSAGE\",\"messageId\":77,\"conversation\":\"group:team\",\"from\":\"bob\",\"text\":\"quiet\",\"sentAt\":\"2026-12-08T10:01:00Z\",\"edited\":false,\"deleted\":false,\"replyTo\":null,\"reactions\":[]}");
            Thread.sleep(100);
            assertEquals(0, team.getUnreadCount());
            assertFalse(notified.get());

            // Live STATUS updates member list online flag
            svc.handleServerLine("{\"event\":\"STATUS\",\"user\":\"bob\",\"online\":true}");
            Thread.sleep(100);
            assertTrue(team.getMembers().stream().anyMatch(m -> m.user().equals("bob") && m.online()));

            // Join by code
            assertTrue(svc.joinGroupByCode("CODE12345678").get(3, TimeUnit.SECONDS).success());
            assertTrue(state.getGroupConversations().stream().anyMatch(c -> c.getId().equals("invited")));

            // Removal handling: MEMBER_REMOVED removes group, clears selection, sets notice
            svc.handleServerLine("{\"event\":\"GROUP_UPDATE\",\"group\":\"team\",\"kind\":\"MEMBER_REMOVED\",\"user\":\"surya\"}");
            Thread.sleep(100);
            assertTrue(state.getGroupConversations().stream().noneMatch(c -> c.getId().equals("team")));
            assertTrue(lastError.get().contains("removed from group 'team'"));

            CompletableFuture<Void> closeDone = new CompletableFuture<>();
            Platform.runLater(() -> {
                stageRef.get().close();
                svc.shutdown();
                closeDone.complete(null);
            });
            closeDone.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void groupSelectionLoadsHistoryClearsUnreadAndScrollsWithoutClick() throws Exception {
        AtomicBoolean historyRequested = new AtomicBoolean(false);
        try (ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        JsonNode req = MAPPER.readTree(line);
                        String id = req.path("id").asText();
                        String type = req.path("type").asText();
                        if ("HISTORY".equals(type) && "group:team".equals(req.path("conversation").asText())) {
                            historyRequested.set(true);
                            StringBuilder msgs = new StringBuilder("[");
                            for (int i = 1; i <= 30; i++) {
                                if (i > 1) msgs.append(",");
                                msgs.append("{\"messageId\":").append(i)
                                        .append(",\"from\":\"bob\",\"text\":\"Group message ").append(i)
                                        .append("\",\"sentAt\":\"2026-12-08T10:").append(String.format("%02d", i % 60))
                                        .append(":00Z\"}");
                            }
                            msgs.append("]");
                            out.println("{\"id\":\"" + id + "\",\"ok\":true,\"messages\":" + msgs + "}");
                        } else if ("GROUP_MEMBERS".equals(type)) {
                            out.println("{\"id\":\"" + id + "\",\"ok\":true,\"group\":\"team\",\"members\":[{\"user\":\"surya\",\"role\":\"ADMIN\",\"online\":true},{\"user\":\"bob\",\"role\":\"MEMBER\",\"online\":true}]}");
                        } else if ("GROUP_PINS".equals(type)) {
                            out.println("{\"id\":\"" + id + "\",\"ok\":true,\"group\":\"team\",\"pins\":[]}");
                        } else {
                            out.println("{\"id\":\"" + id + "\",\"ok\":true}");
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
            AtomicReference<ChatService> svcRef = new AtomicReference<>();
            ClientConnection conn = new ClientConnection(line -> svcRef.get().handleServerLine(line), reason -> {});
            conn.connect("127.0.0.1", server.getLocalPort());

            AtomicReference<Parent> rootRef = new AtomicReference<>();
            AtomicReference<Stage> stageRef = new AtomicReference<>();
            AtomicReference<Conversation> teamRef = new AtomicReference<>();
            CompletableFuture<Void> initDone = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    FXMLLoader loader = new FXMLLoader(
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/fxml/main.fxml")));
                    Parent root = loader.load();
                    MainController controller = loader.getController();
                    ChatService svc = new ChatService(state, conn, err -> {}, controller::onConnectionLost);
                    svcRef.set(svc);

                    Conversation team = new Conversation("team", Conversation.Type.GROUP, false, 3);
                    team.setRole("ADMIN");
                    teamRef.set(team);
                    state.getGroupConversations().add(team);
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

                    ListView<Conversation> groupsList = (ListView<Conversation>) root.lookup("#groupsListView");
                    groupsList.getSelectionModel().select(0);
                    initDone.complete(null);
                } catch (Exception e) {
                    initDone.completeExceptionally(e);
                }
            });
            initDone.get(5, TimeUnit.SECONDS);

            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline && teamRef.get().getMessages().size() < 30) {
                Thread.sleep(40);
            }
            assertTrue(historyRequested.get(), "HISTORY must be requested on group selection without clicking");
            assertEquals(0, teamRef.get().getUnreadCount(), "Unread count must clear on group selection");
            assertTrue(teamRef.get().getMessages().size() >= 30, "History messages must render");

            // Give the two FX pulses time to measure and scroll to bottom
            Thread.sleep(250);
            CompletableFuture<Boolean> atBottomFuture = new CompletableFuture<>();
            Platform.runLater(() -> {
                ListView<?> msgList = (ListView<?>) rootRef.get().lookup("#messageListView");
                msgList.applyCss();
                msgList.layout();
                boolean nearBottom = true;
                for (Node n : msgList.lookupAll(".scroll-bar")) {
                    if (n instanceof ScrollBar sb && sb.getOrientation() == javafx.geometry.Orientation.VERTICAL && sb.isVisible()) {
                        nearBottom = sb.getValue() >= sb.getMax() - 0.1;
                    }
                }
                atBottomFuture.complete(nearBottom);
            });
            assertTrue(atBottomFuture.get(5, TimeUnit.SECONDS), "Group message list must auto-scroll to bottom without click");

            CompletableFuture<Void> closeDone = new CompletableFuture<>();
            Platform.runLater(() -> {
                stageRef.get().close();
                svcRef.get().shutdown();
                closeDone.complete(null);
            });
            closeDone.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void groupTypingIndicatorShowsOneTwoThreeUsersInHeaderAndSidebarAndIgnoresSelf() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        JsonNode req = MAPPER.readTree(line);
                        out.println("{\"id\":\"" + req.path("id").asText() + "\",\"ok\":true}");
                    }
                } catch (Exception ignored) {
                }
            });
            t.setDaemon(true);
            t.start();

            SessionState state = new SessionState();
            state.setCurrentUsername("surya");
            state.setConnected(true);
            AtomicReference<ChatService> svcRef = new AtomicReference<>();
            ClientConnection conn = new ClientConnection(line -> svcRef.get().handleServerLine(line), reason -> {});
            conn.connect("127.0.0.1", server.getLocalPort());

            AtomicReference<Parent> rootRef = new AtomicReference<>();
            AtomicReference<Stage> stageRef = new AtomicReference<>();
            CompletableFuture<Void> initDone = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    FXMLLoader loader = new FXMLLoader(
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/fxml/main.fxml")));
                    Parent root = loader.load();
                    MainController controller = loader.getController();
                    ChatService svc = new ChatService(state, conn, err -> {}, controller::onConnectionLost);
                    svcRef.set(svc);

                    Conversation team = new Conversation("team", Conversation.Type.GROUP, false, 0);
                    team.setHistoryLoaded(true);
                    state.getGroupConversations().add(team);
                    Conversation dm = new Conversation("bob", Conversation.Type.DIRECT, true, 0);
                    dm.setHistoryLoaded(true);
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
                    ((ListView<Conversation>) root.lookup("#groupsListView")).getSelectionModel().select(0);
                    initDone.complete(null);
                } catch (Exception e) {
                    initDone.completeExceptionally(e);
                }
            });
            initDone.get(5, TimeUnit.SECONDS);

            ChatService svc = svcRef.get();
            // Self typing ignored
            svc.handleServerLine("{\"event\":\"TYPING\",\"conversation\":\"group:team\",\"user\":\"surya\",\"typing\":true}");
            Thread.sleep(80);
            assertEquals("", state.getGroupConversations().get(0).getTypingText());

            // 1 user
            svc.handleServerLine("{\"event\":\"TYPING\",\"conversation\":\"group:team\",\"user\":\"bob\",\"typing\":true}");
            Thread.sleep(80);
            assertEquals("bob is typing...", readGroupPreviewAndHeader(rootRef.get(), "bob is typing..."));

            // 2 users
            svc.handleServerLine("{\"event\":\"TYPING\",\"conversation\":\"group:team\",\"user\":\"alice\",\"typing\":true}");
            Thread.sleep(80);
            assertEquals("bob and alice are typing...", readGroupPreviewAndHeader(rootRef.get(), "bob and alice are typing..."));

            // 3 users
            svc.handleServerLine("{\"event\":\"TYPING\",\"conversation\":\"group:team\",\"user\":\"charlie\",\"typing\":true}");
            Thread.sleep(80);
            assertEquals("3 people are typing...", readGroupPreviewAndHeader(rootRef.get(), "3 people are typing..."));

            // typing=false removes only bob
            svc.handleServerLine("{\"event\":\"TYPING\",\"conversation\":\"group:team\",\"user\":\"bob\",\"typing\":false}");
            Thread.sleep(80);
            assertEquals("alice and charlie are typing...", readGroupPreviewAndHeader(rootRef.get(), "alice and charlie are typing..."));

            // DM preview still says "typing..."
            svc.handleServerLine("{\"event\":\"TYPING\",\"conversation\":\"user:bob\",\"user\":\"bob\",\"typing\":true}");
            Thread.sleep(80);
            CompletableFuture<String> dmPreview = new CompletableFuture<>();
            Platform.runLater(() -> {
                ListView<?> chats = (ListView<?>) rootRef.get().lookup("#chatsListView");
                chats.applyCss();
                chats.layout();
                Label preview = findLabelWithText(chats, "typing...");
                dmPreview.complete(preview != null ? preview.getText() : "");
            });
            assertEquals("typing...", dmPreview.get(5, TimeUnit.SECONDS));

            CompletableFuture<Void> closeDone = new CompletableFuture<>();
            Platform.runLater(() -> {
                stageRef.get().close();
                svc.shutdown();
                closeDone.complete(null);
            });
            closeDone.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void groupInfoDialogSizesToContentAndKeepsPinsAndLeaveVisible() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        JsonNode req = MAPPER.readTree(line);
                        out.println("{\"id\":\"" + req.path("id").asText() + "\",\"ok\":true}");
                    }
                } catch (Exception ignored) {
                }
            });
            t.setDaemon(true);
            t.start();

            SessionState state = new SessionState();
            state.setCurrentUsername("surya");
            state.setConnected(true);
            AtomicReference<ChatService> svcRef = new AtomicReference<>();
            ClientConnection conn = new ClientConnection(line -> svcRef.get().handleServerLine(line), reason -> {});
            conn.connect("127.0.0.1", server.getLocalPort());
            ChatService svc = new ChatService(state, conn, err -> {}, r -> {});
            svcRef.set(svc);

            Conversation team = new Conversation("team", Conversation.Type.GROUP, false, 0);
            team.setRole("ADMIN");
            team.getMembers().addAll(
                    new GroupMemberItem("surya", "ADMIN", true),
                    new GroupMemberItem("bob", "MEMBER", false)
            );
            team.getPins().add(new GroupPinItem(10L, "surya", "Pinned msg", "surya", Instant.now()));

            CompletableFuture<Void> checkDone = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    Stage owner = new Stage();
                    owner.setScene(new Scene(new HBox(), 800, 600));
                    owner.show();

                    GroupInfoDialog.show(owner, "dark", team, "surya", svc, id -> {});
                    Stage modal = findModalStage(owner);
                    modal.getScene().getRoot().applyCss();
                    modal.getScene().getRoot().layout();

                    assertTrue(modal.isResizable(), "GroupInfoDialog should be resizable");
                    assertTrue(modal.getWidth() >= 620, "Default width should be ~640, was " + modal.getWidth());
                    assertTrue(modal.getHeight() >= 700, "Default height should be ~720, was " + modal.getHeight());
                    assertTrue(hasButton(modal.getScene().getRoot(), "Leave group"), "Leave group button must be visible");
                    Label pinsHeader = findLabelWithText(modal.getScene().getRoot(), "Pinned messages");
                    assertTrue(pinsHeader != null && pinsHeader.isVisible(), "Pinned messages header must be visible");

                    List<ListView<?>> listViews = new java.util.ArrayList<>();
                    collectListViews(modal.getScene().getRoot(), listViews);
                    assertFalse(listViews.isEmpty());
                    double membersH = listViews.get(0).getHeight();
                    assertTrue(membersH > 0 && membersH < 120,
                            "Members list with 2 items should size to content without a large gap, height=" + membersH);

                    modal.close();
                    owner.close();
                    svc.shutdown();
                    checkDone.complete(null);
                } catch (Throwable err) {
                    checkDone.completeExceptionally(err);
                }
            });
            checkDone.get(5, TimeUnit.SECONDS);
        }
    }

    private static String readGroupPreviewAndHeader(Parent root, String expected) throws Exception {
        CompletableFuture<String> res = new CompletableFuture<>();
        Platform.runLater(() -> {
            root.applyCss();
            root.layout();
            Label header = (Label) root.lookup("#headerStatusLabel");
            ListView<?> groups = (ListView<?>) root.lookup("#groupsListView");
            Label preview = findLabelWithText(groups, expected);
            if (header != null && expected.equals(header.getText()) && preview != null) {
                res.complete(expected);
            } else {
                res.complete("header=" + (header != null ? header.getText() : "null")
                        + ", previewFound=" + (preview != null));
            }
        });
        return res.get(5, TimeUnit.SECONDS);
    }

    private static Label findLabelWithText(Node root, String text) {
        if (root == null || !root.isVisible()) {
            return null;
        }
        if (root instanceof Label l && text.equals(l.getText())) {
            return l;
        }
        if (root instanceof Parent p) {
            for (Node child : p.getChildrenUnmodifiable()) {
                Label found = findLabelWithText(child, text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void collectListViews(Node root, List<ListView<?>> out) {
        if (root instanceof ListView<?> lv) {
            out.add(lv);
        }
        if (root instanceof Parent p) {
            for (Node child : p.getChildrenUnmodifiable()) {
                collectListViews(child, out);
            }
        }
    }

    private static Stage findModalStage(Window owner) {
        return Window.getWindows().stream()
                .filter(w -> w instanceof Stage s && s.getOwner() == owner && s.isShowing())
                .map(w -> (Stage) w)
                .findFirst()
                .orElseThrow();
    }

    private static boolean hasButton(Node root, String text) {
        if (!root.isVisible()) {
            return false;
        }
        if (root instanceof Button b && text.equals(b.getText())) {
            return true;
        }
        if (root instanceof Parent p) {
            for (Node child : p.getChildrenUnmodifiable()) {
                if (hasButton(child, text)) {
                    return true;
                }
            }
        }
        return false;
    }
}
