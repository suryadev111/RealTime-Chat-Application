package com.surya.chat.client.ui;

import com.surya.chat.client.model.ChatMessage;
import com.surya.chat.client.model.Conversation;
import com.surya.chat.client.model.Conversation.Type;
import com.surya.chat.client.model.SessionState;
import com.surya.chat.client.service.ChatService;
import com.surya.chat.client.util.AvatarFactory;
import com.surya.chat.client.util.Prefs;
import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.collections.transformation.FilteredList;
import javafx.fxml.FXML;
import javafx.geometry.Orientation;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/**
 * Controller for {@code main.fxml}: binds sidebar DMs and groups, chat header,
 * live message list with history loading and smart auto-scroll, dialogs, and logout.
 */
public class MainController {

    private static final int HISTORY_LIMIT = 50;

    @FXML
    private TextField searchField;
    @FXML
    private ListView<Conversation> chatsListView;
    @FXML
    private ListView<Conversation> groupsListView;
    @FXML
    private StackPane footerAvatar;
    @FXML
    private Label footerAvatarLetter;
    @FXML
    private Label footerUsernameLabel;
    @FXML
    private Label footerStatusLabel;
    @FXML
    private Button settingsButton;
    @FXML
    private HBox disconnectBanner;
    @FXML
    private Label disconnectBannerLabel;
    @FXML
    private Button reconnectButton;
    @FXML
    private VBox emptyStatePane;
    @FXML
    private VBox activeChatPane;
    @FXML
    private StackPane headerAvatar;
    @FXML
    private Label headerAvatarLetter;
    @FXML
    private Label headerHashLabel;
    @FXML
    private Label headerNameLabel;
    @FXML
    private Label headerStatusLabel;
    @FXML
    private Button leaveGroupButton;
    @FXML
    private ListView<ChatMessage> messageListView;
    @FXML
    private Label errorNoticeLabel;
    @FXML
    private TextField messageInputField;
    @FXML
    private Button sendButton;

    private SessionState sessionState;
    private ChatService chatService;
    private Prefs prefs;
    private Runnable onThemeChanged;
    private Runnable onLogout;

    private FilteredList<Conversation> filteredDirect;
    private boolean updatingSelection;
    private Conversation observedConversation;
    private ListChangeListener<ChatMessage> activeMessageListener;

    public void init(SessionState sessionState, ChatService chatService, Runnable onLogout) {
        init(sessionState, chatService, new Prefs(), null, onLogout);
    }

    public void init(
            SessionState sessionState,
            ChatService chatService,
            Prefs prefs,
            Runnable onThemeChanged,
            Runnable onLogout) {
        this.sessionState = sessionState;
        this.chatService = chatService;
        this.prefs = prefs;
        this.onThemeChanged = onThemeChanged;
        this.onLogout = onLogout;

        String username = sessionState.getCurrentUsername();
        footerUsernameLabel.setText(username);
        footerStatusLabel.setText("online");
        AvatarFactory.applyAvatar(footerAvatar, footerAvatarLetter, username);

        filteredDirect = new FilteredList<>(sessionState.getDirectConversations(), c -> true);
        searchField.textProperty().addListener((obs, oldVal, query) -> {
            String filter = query == null ? "" : query.trim().toLowerCase();
            filteredDirect.setPredicate(conv -> filter.isEmpty() || conv.getId().toLowerCase().contains(filter));
        });

        chatsListView.setItems(filteredDirect);
        chatsListView.setCellFactory(list -> new ConversationCell());

        groupsListView.setItems(sessionState.getGroupConversations());
        groupsListView.setCellFactory(list -> new ConversationCell());

        messageListView.setCellFactory(list -> new MessageCell());

        chatsListView.getSelectionModel().selectedItemProperty().addListener((obs, oldConv, newConv) -> {
            if (updatingSelection || newConv == null) {
                return;
            }
            updatingSelection = true;
            groupsListView.getSelectionModel().clearSelection();
            updatingSelection = false;
            selectConversation(newConv);
        });

        groupsListView.getSelectionModel().selectedItemProperty().addListener((obs, oldConv, newConv) -> {
            if (updatingSelection || newConv == null) {
                return;
            }
            updatingSelection = true;
            chatsListView.getSelectionModel().clearSelection();
            updatingSelection = false;
            selectConversation(newConv);
        });

        sessionState.selectedConversationProperty().addListener((obs, oldConv, newConv) -> {
            if (newConv == null) {
                clearSelectedConversation();
                return;
            }
            if (newConv.getType() == Type.DIRECT && !newConv.equals(chatsListView.getSelectionModel().getSelectedItem())) {
                chatsListView.getSelectionModel().select(newConv);
            } else if (newConv.getType() == Type.GROUP && !newConv.equals(groupsListView.getSelectionModel().getSelectedItem())) {
                groupsListView.getSelectionModel().select(newConv);
            }
        });
    }

    @FXML
    private void onSearchEnter() {
        String target = searchField.getText() != null ? searchField.getText().trim() : "";
        if (target.isEmpty() || target.equals(sessionState.getCurrentUsername()) || chatService == null) {
            return;
        }
        Conversation conv = chatService.openDirectConversation(target);
        searchField.clear();
        chatsListView.getSelectionModel().select(conv);
        selectConversation(conv);
        messageInputField.requestFocus();
    }

    @FXML
    private void onSendMessage() {
        clearErrorNotice();
        String text = messageInputField.getText();
        Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
        if (text == null || text.isBlank() || active == null || chatService == null) {
            return;
        }
        if (active.getType() == Type.DIRECT) {
            chatService.sendDirectMessage(active.getId(), text);
        } else {
            chatService.sendGroupMessage(active.getId(), text);
        }
        messageInputField.clear();
    }

    @FXML
    private void onNewGroup() {
        if (chatService == null) {
            return;
        }
        Window owner = settingsButton.getScene() != null ? settingsButton.getScene().getWindow() : null;
        NewGroupDialog.showCreate(owner, prefs.getTheme(), chatService::createGroup);
    }

    @FXML
    private void onJoinGroup() {
        if (chatService == null) {
            return;
        }
        Window owner = settingsButton.getScene() != null ? settingsButton.getScene().getWindow() : null;
        NewGroupDialog.showJoin(owner, prefs.getTheme(), chatService::joinGroup);
    }

    @FXML
    private void onLeaveGroup() {
        Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
        if (active == null || active.getType() != Type.GROUP || chatService == null) {
            return;
        }
        chatService.leaveGroup(active.getId()).thenAccept(result -> {
            if (!result.success()) {
                Platform.runLater(() -> showErrorNotice(result.message()));
            }
        });
    }

    @FXML
    private void onOpenSettings() {
        ContextMenu menu = new ContextMenu();
        menu.getStyleClass().add("settings-menu");

        MenuItem settingsItem = new MenuItem("Settings...");
        settingsItem.setOnAction(e -> {
            Window owner = settingsButton.getScene() != null ? settingsButton.getScene().getWindow() : null;
            SettingsDialog.show(owner, prefs, onThemeChanged);
        });

        MenuItem logoutItem = new MenuItem("Log out");
        logoutItem.setOnAction(e -> {
            if (chatService != null) {
                chatService.logout(onLogout);
            }
        });

        menu.getItems().addAll(settingsItem, logoutItem);
        menu.show(settingsButton, Side.TOP, 0, -4);
    }

    @FXML
    private void onReconnect() {
        if (chatService != null) {
            chatService.triggerReconnectNow();
        }
    }

    public void showErrorNotice(String reason) {
        errorNoticeLabel.setText(reason != null ? reason : "Server error");
        errorNoticeLabel.setVisible(true);
        errorNoticeLabel.setManaged(true);
    }

    public void onConnectionLost(String reason) {
        disconnectBannerLabel.setText("Disconnected");
        reconnectButton.setDisable(false);
        disconnectBanner.setVisible(true);
        disconnectBanner.setManaged(true);
        footerStatusLabel.setText("offline");
        messageInputField.setDisable(true);
        sendButton.setDisable(true);
    }

    public void onReconnecting(String statusText) {
        disconnectBannerLabel.setText(statusText != null ? statusText : "Reconnecting...");
        reconnectButton.setDisable(true);
        disconnectBanner.setVisible(true);
        disconnectBanner.setManaged(true);
    }

    public void onReconnected() {
        disconnectBanner.setVisible(false);
        disconnectBanner.setManaged(false);
        reconnectButton.setDisable(false);
        footerStatusLabel.setText("online");
        messageInputField.setDisable(false);
        sendButton.setDisable(false);
    }

    private void clearErrorNotice() {
        errorNoticeLabel.setText("");
        errorNoticeLabel.setVisible(false);
        errorNoticeLabel.setManaged(false);
    }

    private void clearSelectedConversation() {
        emptyStatePane.setVisible(true);
        emptyStatePane.setManaged(true);
        activeChatPane.setVisible(false);
        activeChatPane.setManaged(false);
        headerAvatar.setVisible(false);
        headerAvatar.setManaged(false);
        headerHashLabel.setVisible(false);
        headerHashLabel.setManaged(false);
        leaveGroupButton.setVisible(false);
        leaveGroupButton.setManaged(false);
        headerNameLabel.setText("Select a conversation");
        headerStatusLabel.setText("Choose a user or press Enter in search");
        headerStatusLabel.getStyleClass().removeAll("header-status-online", "header-status-offline");
        headerStatusLabel.getStyleClass().add("header-status-offline");
        messageListView.setItems(null);
    }

    private void selectConversation(Conversation conversation) {
        emptyStatePane.setVisible(false);
        emptyStatePane.setManaged(false);
        activeChatPane.setVisible(true);
        activeChatPane.setManaged(true);
        clearErrorNotice();
        conversation.setUnreadCount(0);
        sessionState.setSelectedConversation(conversation);

        boolean isDirect = conversation.getType() == Type.DIRECT;
        headerAvatar.setVisible(isDirect);
        headerAvatar.setManaged(isDirect);
        headerHashLabel.setVisible(!isDirect);
        headerHashLabel.setManaged(!isDirect);
        leaveGroupButton.setVisible(!isDirect);
        leaveGroupButton.setManaged(!isDirect);

        headerNameLabel.setText(conversation.getId());
        updateHeaderStatus(conversation);

        if (observedConversation != null && activeMessageListener != null) {
            observedConversation.getMessages().removeListener(activeMessageListener);
        }

        observedConversation = conversation;
        messageListView.setItems(conversation.getMessages());

        activeMessageListener = change -> {
            boolean shouldScroll = isScrolledNearBottom();
            while (change.next()) {
                if (change.wasAdded()) {
                    boolean addedOutgoing = change.getAddedSubList().stream().anyMatch(m -> !m.incoming() && !m.daySeparator());
                    if (shouldScroll || addedOutgoing) {
                        Platform.runLater(() -> {
                            int size = conversation.getMessages().size();
                            if (size > 0) {
                                messageListView.scrollTo(size - 1);
                            }
                        });
                    }
                }
            }
        };
        conversation.getMessages().addListener(activeMessageListener);
        conversation.onlineProperty().addListener((obs, oldVal, newVal) -> {
            if (conversation.equals(sessionState.getSelectedConversation())) {
                updateHeaderStatus(conversation);
            }
        });

        chatService.requestHistoryIfNeeded(conversation, HISTORY_LIMIT);

        int size = conversation.getMessages().size();
        if (size > 0) {
            Platform.runLater(() -> messageListView.scrollTo(size - 1));
        }
    }

    private void updateHeaderStatus(Conversation conversation) {
        headerStatusLabel.getStyleClass().removeAll("header-status-online", "header-status-offline");
        if (conversation.getType() == Type.DIRECT) {
            AvatarFactory.applyAvatar(headerAvatar, headerAvatarLetter, conversation.getId());
            boolean online = conversation.isOnline();
            headerStatusLabel.setText(online ? "online" : "offline");
            headerStatusLabel.getStyleClass().add(online ? "header-status-online" : "header-status-offline");
        } else {
            headerStatusLabel.setText("group chat");
            headerStatusLabel.getStyleClass().add("header-status-offline");
        }
    }

    private boolean isScrolledNearBottom() {
        for (Node node : messageListView.lookupAll(".scroll-bar")) {
            if (node instanceof ScrollBar sb && sb.getOrientation() == Orientation.VERTICAL) {
                if (!sb.isVisible()) {
                    return true;
                }
                return sb.getValue() >= sb.getMax() - 0.05;
            }
        }
        return true;
    }
}
