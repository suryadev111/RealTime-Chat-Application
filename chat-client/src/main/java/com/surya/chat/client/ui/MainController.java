package com.surya.chat.client.ui;

import com.surya.chat.client.model.ChatMessage;
import com.surya.chat.client.model.Conversation;
import com.surya.chat.client.model.Conversation.Type;
import com.surya.chat.client.model.SessionState;
import com.surya.chat.client.net.ServerMessage.AttachmentItem;
import com.surya.chat.client.net.ServerMessage.MessageSearchItem;
import com.surya.chat.client.net.ServerMessage.UserSearchItem;
import com.surya.chat.client.service.ChatService;
import com.surya.chat.client.service.FileTransferService;
import com.surya.chat.client.util.AvatarFactory;
import com.surya.chat.client.util.Prefs;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.collections.SetChangeListener;
import javafx.collections.transformation.FilteredList;
import javafx.fxml.FXML;
import javafx.geometry.Orientation;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * Controller for {@code main.fxml}: binds sidebar DMs and groups, chat header,
 * live message list with history loading and smart auto-scroll, dialogs, and logout.
 */
public class MainController {

    private static final int HISTORY_LIMIT = 50;

    @FXML
    private TextField searchField;
    @FXML
    private ListView<UserSearchItem> userSearchResultsList;
    @FXML
    private ListView<Conversation> chatsListView;
    @FXML
    private ListView<Conversation> groupsListView;
    @FXML
    private VBox archivedSection;
    @FXML
    private Button archivedToggleButton;
    @FXML
    private ListView<Conversation> archivedListView;
    @FXML
    private StackPane footerAvatar;
    @FXML
    private Label footerAvatarLetter;
    @FXML
    private Label footerUsernameLabel;
    @FXML
    private Label footerStatusLabel;
    @FXML
    private Label footerTlsLabel;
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
    private Button groupInfoButton;
    @FXML
    private Button leaveGroupButton;
    @FXML
    private Button inChatSearchButton;
    @FXML
    private Button blockUserButton;
    @FXML
    private VBox inChatSearchContainer;
    @FXML
    private TextField inChatSearchField;
    @FXML
    private TextField searchFromDateField;
    @FXML
    private TextField searchToDateField;
    @FXML
    private ListView<MessageSearchItem> inChatSearchResultsList;
    @FXML
    private HBox blockedBanner;
    @FXML
    private Label blockedBannerLabel;
    @FXML
    private HBox inputBar;
    @FXML
    private HBox pinnedBanner;
    @FXML
    private Label pinnedBannerLabel;
    @FXML
    private HBox historyRetryBanner;
    @FXML
    private Label historyRetryLabel;
    @FXML
    private Button retryHistoryButton;
    @FXML
    private ListView<ChatMessage> messageListView;
    @FXML
    private Label errorNoticeLabel;
    @FXML
    private HBox composeModeBar;
    @FXML
    private Label composeModeTitle;
    @FXML
    private Label composeModePreview;
    @FXML
    private Button cancelComposeModeButton;
    @FXML
    private HBox pendingAttachmentBar;
    @FXML
    private Label pendingAttachmentName;
    @FXML
    private Label pendingAttachmentSize;
    @FXML
    private ProgressBar uploadProgressBar;
    @FXML
    private Label uploadErrorLabel;
    @FXML
    private Button retryUploadButton;
    @FXML
    private Button cancelUploadButton;
    @FXML
    private Button removeAttachmentButton;
    @FXML
    private Button attachButton;
    @FXML
    private TextField messageInputField;
    @FXML
    private Button sendButton;

    private SessionState sessionState;
    private ChatService chatService;
    private FileTransferService fileTransferService;
    private Prefs prefs;
    private Runnable onThemeChanged;
    private Runnable onLogout;

    private java.nio.file.Path pendingFile;
    private AttachmentItem pendingUploadedAttachment;
    private String pendingClientMsgId;
    private FileTransferService.CancellationToken activeUploadCancel;
    private boolean uploadInProgress;
    private String pendingCaptionSnapshot;
    private Conversation pendingTargetConversation;
    private ChatMessage pendingReplySnapshot;

    private FilteredList<Conversation> filteredDirect;
    private FilteredList<Conversation> filteredGroups;
    private final ObservableList<Conversation> archivedItems = FXCollections.observableArrayList();
    private boolean archivedExpanded;
    private PauseTransition userSearchDebounce;
    private boolean updatingSelection;
    private ChatMessage replyTarget;
    private ChatMessage editTarget;
    private Conversation editConversation;
    private long highlightedMessageId = -1L;
    private PauseTransition highlightTimer;
    private Conversation observedHistoryConv;
    private final ChangeListener<String> historyErrorListener = (obs, oldVal, newVal) -> updateHistoryRetryBanner(newVal);
    private final ChangeListener<String> headerTypingListener = (obs, oldVal, newVal) -> {
        Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
        if (active != null) {
            updateHeaderStatus(active);
        }
    };
    private final ChangeListener<String> headerNameListener = (obs, oldVal, newVal) -> {
        if (newVal != null && headerNameLabel != null) {
            headerNameLabel.setText(newVal);
        }
    };
    private final ListChangeListener<com.surya.chat.client.net.ServerMessage.GroupPinItem> pinsListener =
            change -> updatePinnedBanner();
    private PauseTransition typingStopTimer;
    private Conversation typingActiveConv;
    private long lastMarkedReadId = -1L;
    private boolean readHooksAttached;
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
        this.fileTransferService = new FileTransferService(sessionState);
        this.prefs = prefs;
        this.onThemeChanged = onThemeChanged;
        this.onLogout = onLogout;

        String username = sessionState.getCurrentUsername();
        footerUsernameLabel.setText(username);
        footerStatusLabel.setText("online");
        updateTlsIndicator();
        AvatarFactory.applyAvatar(footerAvatar, footerAvatarLetter, username);

        filteredDirect = new FilteredList<>(sessionState.getDirectConversations(), c -> !c.isArchived());
        filteredGroups = new FilteredList<>(sessionState.getGroupConversations(), c -> !c.isArchived());

        userSearchDebounce = new PauseTransition(Duration.millis(300));
        userSearchDebounce.setOnFinished(ev -> runDebouncedUserSearch());

        searchField.textProperty().addListener((obs, oldVal, query) -> {
            String filter = query == null ? "" : query.trim().toLowerCase();
            filteredDirect.setPredicate(conv -> !conv.isArchived() && (filter.isEmpty() || conv.getId().toLowerCase().contains(filter)));
            filteredGroups.setPredicate(conv -> !conv.isArchived() && (filter.isEmpty() || conv.getId().toLowerCase().contains(filter)));
            if (filter.length() >= 2 && chatService != null) {
                userSearchDebounce.playFromStart();
            } else {
                userSearchDebounce.stop();
                if (userSearchResultsList != null) {
                    userSearchResultsList.setVisible(false);
                    userSearchResultsList.setManaged(false);
                }
            }
        });

        setupUserSearchResultsList();
        setupInChatSearchResultsList();

        chatsListView.setItems(filteredDirect);
        chatsListView.setCellFactory(list -> createConversationCell());

        groupsListView.setItems(filteredGroups);
        groupsListView.setCellFactory(list -> createConversationCell());

        if (archivedListView != null) {
            archivedListView.setItems(archivedItems);
            archivedListView.setCellFactory(list -> createConversationCell());
            archivedListView.getSelectionModel().selectedItemProperty().addListener((obs, oldSel, newSel) -> {
                if (!updatingSelection && newSel != null) {
                    updatingSelection = true;
                    chatsListView.getSelectionModel().clearSelection();
                    groupsListView.getSelectionModel().clearSelection();
                    updatingSelection = false;
                    selectConversation(newSel);
                }
            });
        }

        ListChangeListener<Conversation> archiveSyncListener = c -> {
            while (c.next()) {
                for (Conversation added : c.getAddedSubList()) {
                    added.archivedProperty().addListener((o, ov, nv) -> refreshArchivedAndFilters());
                }
            }
            refreshArchivedAndFilters();
        };
        sessionState.getDirectConversations().forEach(c -> c.archivedProperty().addListener((o, ov, nv) -> refreshArchivedAndFilters()));
        sessionState.getGroupConversations().forEach(c -> c.archivedProperty().addListener((o, ov, nv) -> refreshArchivedAndFilters()));
        sessionState.getDirectConversations().addListener(archiveSyncListener);
        sessionState.getGroupConversations().addListener(archiveSyncListener);
        refreshArchivedAndFilters();

        sessionState.getBlockedUsers().addListener((SetChangeListener<String>) change -> {
            Conversation active = sessionState.getSelectedConversation();
            if (active != null) {
                updateBlockedBanner(active);
                updateHeaderStatus(active);
            }
        });

        if (chatService != null) {
            chatService.requestBlockedUsers();
            chatService.requestConversationSettings();
            chatService.requestPreferences();
        }

        messageListView.setCellFactory(list -> new MessageCell(
                new MessageCell.ActionListener() {
                    @Override
                    public void onReply(ChatMessage message) {
                        startReply(message);
                    }

                    @Override
                    public void onEdit(ChatMessage message) {
                        startEdit(message);
                    }

                    @Override
                    public void onDelete(ChatMessage message) {
                        requestDelete(message);
                    }

                    @Override
                    public void onJumpToMessage(long messageId) {
                        jumpToMessage(messageId);
                    }

                    @Override
                    public void onReact(ChatMessage message, String emoji, boolean on) {
                        Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
                        if (active != null && chatService != null) {
                            chatService.toggleReaction(active, message, emoji, on);
                        }
                    }

                    @Override
                    public void onPin(ChatMessage message, boolean pin) {
                        Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
                        if (active != null && active.getType() == Type.GROUP && chatService != null) {
                            chatService.pinGroupMessage(active.getId(), message.messageId(), pin);
                        }
                    }

                    @Override
                    public void onOpenAttachment(ChatMessage message) {
                        openImagePreview(message);
                    }

                    @Override
                    public void onDownloadAttachment(ChatMessage message) {
                        downloadAttachment(message);
                    }
                },
                () -> highlightedMessageId,
                () -> {
                    Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
                    return active != null && active.getType() == Type.GROUP && active.isAdmin();
                },
                msgId -> {
                    Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
                    return active != null && active.getPins().stream().anyMatch(p -> p.messageId() == msgId);
                },
                attId -> fileTransferService.loadThumbnail(attId)));

        if (activeChatPane != null) {
            activeChatPane.setOnDragOver(ev -> {
                if (ev.getDragboard().hasFiles() && sessionState != null && sessionState.getSelectedConversation() != null) {
                    ev.acceptTransferModes(javafx.scene.input.TransferMode.COPY);
                }
                ev.consume();
            });
            activeChatPane.setOnDragDropped(ev -> {
                var db = ev.getDragboard();
                boolean ok = false;
                if (db.hasFiles() && !db.getFiles().isEmpty()) {
                    stagePendingFile(db.getFiles().get(0).toPath());
                    ok = true;
                }
                ev.setDropCompleted(ok);
                ev.consume();
            });
        }

        messageListView.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            ChatMessage selected = messageListView.getSelectionModel().getSelectedItem();
            if (selected == null) {
                return;
            }
            if (event.getCode() == KeyCode.R && !event.isControlDown() && !event.isMetaDown()) {
                if (!selected.daySeparator() && !selected.deleted() && selected.messageId() > 0) {
                    startReply(selected);
                    event.consume();
                }
            } else if (event.getCode() == KeyCode.E && !event.isControlDown() && !event.isMetaDown()) {
                if (!selected.incoming() && !selected.daySeparator() && !selected.deleted() && selected.messageId() > 0) {
                    startEdit(selected);
                    event.consume();
                }
            } else if (event.getCode() == KeyCode.DELETE) {
                if (!selected.incoming() && !selected.daySeparator() && !selected.deleted() && selected.messageId() > 0) {
                    requestDelete(selected);
                    event.consume();
                }
            }
        });

        messageInputField.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ESCAPE && (replyTarget != null || editTarget != null)) {
                clearComposeMode();
                event.consume();
            }
        });

        typingStopTimer = new PauseTransition(Duration.seconds(4));
        typingStopTimer.setOnFinished(e -> stopTypingNow());
        messageInputField.textProperty().addListener((obs, oldText, newText) -> {
            Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
            if (active == null || chatService == null || editTarget != null) {
                return;
            }
            if (newText != null && !newText.isBlank()) {
                typingActiveConv = active;
                chatService.sendTyping(active, true);
                typingStopTimer.playFromStart();
            } else {
                stopTypingNow();
            }
        });

        messageListView.sceneProperty().addListener((obs, oldScene, newScene) -> attachReadHooksIfReady());

        sessionState.selectedConversationProperty().addListener((obs, oldConv, newConv) -> {
            if (newConv == null) {
                updatingSelection = true;
                chatsListView.getSelectionModel().clearSelection();
                groupsListView.getSelectionModel().clearSelection();
                updatingSelection = false;
                clearSelectedConversation();
            }
        });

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
        if (active == null || chatService == null) {
            return;
        }
        if (editTarget != null) {
            if (text == null || text.isBlank()) {
                return;
            }
            Conversation targetConv = editConversation != null ? editConversation : active;
            ChatMessage editing = editTarget;
            clearComposeMode();
            messageInputField.clear();
            chatService.editMessage(targetConv, editing, text);
            return;
        }
        if (pendingFile != null) {
            if (uploadInProgress) {
                return;
            }
            if (pendingUploadedAttachment != null) {
                sendWithUploadedAttachment(active, text != null ? text : "", replyTarget, pendingUploadedAttachment);
                return;
            }
            startUploadAndSend(active, text != null ? text : "", replyTarget);
            return;
        }
        if (text == null || text.isBlank()) {
            return;
        }
        stopTypingNow();
        ChatMessage replyingTo = replyTarget;
        clearComposeMode();
        if (active.getType() == Type.DIRECT) {
            chatService.sendDirectMessage(active.getId(), text, replyingTo);
        } else {
            chatService.sendGroupMessage(active.getId(), text, replyingTo);
        }
        messageInputField.clear();
    }

    @FXML
    private void onAttachFile() {
        Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
        if (active == null || messageInputField == null || messageInputField.getScene() == null) {
            return;
        }
        javafx.stage.FileChooser chooser = new javafx.stage.FileChooser();
        chooser.setTitle("Attach file or image");
        chooser.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter(
                "Allowed files (JPG, PNG, PDF, DOCX, TXT)",
                "*.jpg", "*.jpeg", "*.png", "*.pdf", "*.docx", "*.txt"
        ));
        java.io.File chosen = chooser.showOpenDialog(messageInputField.getScene().getWindow());
        if (chosen != null) {
            stagePendingFile(chosen.toPath());
        }
    }

    public void stagePendingFile(java.nio.file.Path file) {
        clearErrorNotice();
        String precheck = FileTransferService.validateClientPrecheck(file);
        if (precheck != null) {
            showErrorNotice(precheck);
            return;
        }
        if (activeUploadCancel != null) {
            activeUploadCancel.cancel();
            activeUploadCancel = null;
        }
        uploadInProgress = false;
        pendingFile = file;
        pendingUploadedAttachment = null;
        pendingClientMsgId = java.util.UUID.randomUUID().toString();
        if (pendingAttachmentName != null) {
            pendingAttachmentName.setText(file.getFileName().toString());
        }
        if (pendingAttachmentSize != null) {
            try {
                pendingAttachmentSize.setText(FileTransferService.formatSize(java.nio.file.Files.size(file)));
            } catch (Exception ignored) {
                pendingAttachmentSize.setText("");
            }
        }
        setUploadState(false, false, null);
        if (pendingAttachmentBar != null) {
            pendingAttachmentBar.setVisible(true);
            pendingAttachmentBar.setManaged(true);
        }
    }

    @FXML
    private void onRemovePendingAttachment() {
        if (activeUploadCancel != null) {
            activeUploadCancel.cancel();
            activeUploadCancel = null;
        }
        uploadInProgress = false;
        pendingFile = null;
        pendingUploadedAttachment = null;
        pendingClientMsgId = null;
        pendingCaptionSnapshot = null;
        pendingTargetConversation = null;
        pendingReplySnapshot = null;
        if (pendingAttachmentBar != null) {
            pendingAttachmentBar.setVisible(false);
            pendingAttachmentBar.setManaged(false);
        }
        setUploadState(false, false, null);
    }

    @FXML
    private void onCancelUpload() {
        if (activeUploadCancel != null) {
            activeUploadCancel.cancel();
        }
        uploadInProgress = false;
        setUploadState(false, true, "Upload cancelled. Click Retry or Remove.");
    }

    @FXML
    private void onRetryUpload() {
        if (pendingFile == null) {
            return;
        }
        Conversation active = pendingTargetConversation != null
                ? pendingTargetConversation
                : (sessionState != null ? sessionState.getSelectedConversation() : null);
        if (active == null) {
            return;
        }
        if (pendingUploadedAttachment != null) {
            String caption = pendingCaptionSnapshot != null ? pendingCaptionSnapshot
                    : (messageInputField.getText() != null ? messageInputField.getText() : "");
            sendWithUploadedAttachment(active, caption, pendingReplySnapshot, pendingUploadedAttachment);
            return;
        }
        String caption = messageInputField != null && messageInputField.getText() != null
                ? messageInputField.getText() : (pendingCaptionSnapshot != null ? pendingCaptionSnapshot : "");
        startUploadAndSend(active, caption, pendingReplySnapshot != null ? pendingReplySnapshot : replyTarget);
    }

    private void startUploadAndSend(Conversation targetConv, String caption, ChatMessage replyingTo) {
        if (fileTransferService == null || pendingFile == null) {
            return;
        }
        uploadInProgress = true;
        pendingTargetConversation = targetConv;
        pendingCaptionSnapshot = caption;
        pendingReplySnapshot = replyingTo;
        FileTransferService.CancellationToken cancel = new FileTransferService.CancellationToken();
        activeUploadCancel = cancel;
        setUploadState(true, false, null);
        if (uploadProgressBar != null) {
            uploadProgressBar.setProgress(0);
        }

        fileTransferService.uploadFile(pendingFile, pct -> {
            if (uploadProgressBar != null && activeUploadCancel == cancel) {
                uploadProgressBar.setProgress(pct);
            }
        }, cancel).whenComplete((att, err) -> Platform.runLater(() -> {
            if (activeUploadCancel != cancel) {
                return;
            }
            uploadInProgress = false;
            activeUploadCancel = null;
            if (err != null) {
                Throwable cause = err.getCause() != null ? err.getCause() : err;
                String msg = cause.getMessage() != null ? cause.getMessage() : "Upload failed";
                if (!cancel.isCancelled()) {
                    setUploadState(false, true, msg);
                }
                return;
            }
            pendingUploadedAttachment = att;
            sendWithUploadedAttachment(targetConv, caption, replyingTo, att);
        }));
    }

    private void sendWithUploadedAttachment(
            Conversation targetConv, String caption, ChatMessage replyingTo, AttachmentItem att) {
        stopTypingNow();
        String clientMsgId = pendingClientMsgId != null ? pendingClientMsgId : java.util.UUID.randomUUID().toString();
        clearComposeMode();
        if (targetConv.getType() == Type.DIRECT) {
            chatService.sendDirectMessage(targetConv.getId(), caption, replyingTo, att, clientMsgId);
        } else {
            chatService.sendGroupMessage(targetConv.getId(), caption, replyingTo, att, clientMsgId);
        }
        if (messageInputField != null) {
            messageInputField.clear();
        }
        onRemovePendingAttachment();
    }

    private void setUploadState(boolean uploading, boolean showRetry, String errorMsg) {
        if (uploadProgressBar != null) {
            uploadProgressBar.setVisible(uploading);
            uploadProgressBar.setManaged(uploading);
        }
        if (cancelUploadButton != null) {
            cancelUploadButton.setVisible(uploading);
            cancelUploadButton.setManaged(uploading);
        }
        if (retryUploadButton != null) {
            retryUploadButton.setVisible(showRetry);
            retryUploadButton.setManaged(showRetry);
        }
        boolean hasErr = errorMsg != null && !errorMsg.isBlank();
        if (uploadErrorLabel != null) {
            uploadErrorLabel.setText(hasErr ? errorMsg : "");
            uploadErrorLabel.setVisible(hasErr);
            uploadErrorLabel.setManaged(hasErr);
        }
    }

    private void openImagePreview(ChatMessage message) {
        if (message == null || message.attachment() == null || fileTransferService == null) {
            return;
        }
        AttachmentItem att = message.attachment();
        Stage preview = new Stage();
        if (messageListView != null && messageListView.getScene() != null) {
            preview.initOwner(messageListView.getScene().getWindow());
        }
        preview.initModality(javafx.stage.Modality.WINDOW_MODAL);
        preview.setTitle(att.name());

        javafx.scene.image.ImageView iv = new javafx.scene.image.ImageView();
        iv.setPreserveRatio(true);
        iv.setFitWidth(720);
        iv.setFitHeight(520);
        Label statusLbl = new Label("Loading image...");
        statusLbl.getStyleClass().add("compose-mode-preview");
        Button dlBtn = new Button("Download");
        dlBtn.getStyleClass().add("primary-button");
        dlBtn.setOnAction(e -> downloadAttachment(message));
        Button closeBtn = new Button("Close");
        closeBtn.getStyleClass().add("secondary-button");
        closeBtn.setOnAction(e -> preview.close());
        HBox footer = new HBox(10, statusLbl, new Region(), dlBtn, closeBtn);
        HBox.setHgrow(footer.getChildren().get(1), Priority.ALWAYS);
        footer.setAlignment(javafx.geometry.Pos.CENTER_LEFT);

        VBox root = new VBox(12, iv, footer);
        root.setPadding(new javafx.geometry.Insets(16));
        root.setAlignment(javafx.geometry.Pos.CENTER);
        root.getStyleClass().add("dialog-root");
        Scene scene = new Scene(root, 760, 600);
        String themeCss = prefs != null && "light".equalsIgnoreCase(prefs.getTheme())
                ? "/com/surya/chat/client/css/theme-light.css"
                : "/com/surya/chat/client/css/theme-dark.css";
        scene.getStylesheets().addAll(
                Objects.requireNonNull(getClass().getResource(themeCss)).toExternalForm(),
                Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/components.css")).toExternalForm()
        );
        preview.setScene(scene);
        preview.show();

        fileTransferService.loadFullImage(att.id()).whenComplete((img, err) -> Platform.runLater(() -> {
            if (err != null || img == null || img.isError()) {
                Throwable cause = err != null && err.getCause() != null ? err.getCause() : err;
                statusLbl.setText(cause != null && cause.getMessage() != null ? cause.getMessage() : "Failed to load image");
                return;
            }
            iv.setImage(img);
            statusLbl.setText(att.name() + " (" + FileTransferService.formatSize(att.size()) + ")");
        }));
    }

    private void downloadAttachment(ChatMessage message) {
        if (message == null || message.attachment() == null || fileTransferService == null
                || messageListView == null || messageListView.getScene() == null) {
            return;
        }
        AttachmentItem att = message.attachment();
        javafx.stage.FileChooser chooser = new javafx.stage.FileChooser();
        chooser.setTitle("Save attachment");
        chooser.setInitialFileName(att.name());
        java.io.File dest = chooser.showSaveDialog(messageListView.getScene().getWindow());
        if (dest == null) {
            return;
        }
        startDownloadDialog(att, dest.toPath());
    }

    private void startDownloadDialog(AttachmentItem att, java.nio.file.Path dest) {
        Stage dlg = new Stage();
        if (messageListView != null && messageListView.getScene() != null) {
            dlg.initOwner(messageListView.getScene().getWindow());
        }
        dlg.initModality(javafx.stage.Modality.WINDOW_MODAL);
        dlg.setTitle("Downloading " + att.name());

        Label nameLbl = new Label("Saving " + att.name() + " (" + FileTransferService.formatSize(att.size()) + ")");
        nameLbl.getStyleClass().add("compose-mode-title");
        ProgressBar bar = new ProgressBar(0);
        bar.setMaxWidth(Double.MAX_VALUE);
        bar.getStyleClass().add("transfer-progress-bar");
        Label errLbl = new Label();
        errLbl.getStyleClass().add("history-retry-label");
        errLbl.setWrapText(true);
        errLbl.setVisible(false);
        errLbl.setManaged(false);
        Button retryBtn = new Button("Retry");
        retryBtn.getStyleClass().add("section-action-button");
        retryBtn.setVisible(false);
        retryBtn.setManaged(false);
        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().add("secondary-button");
        HBox actions = new HBox(10, new Region(), retryBtn, cancelBtn);
        HBox.setHgrow(actions.getChildren().get(0), Priority.ALWAYS);

        VBox box = new VBox(10, nameLbl, bar, errLbl, actions);
        box.setPadding(new javafx.geometry.Insets(16));
        box.getStyleClass().add("dialog-root");
        Scene scene = new Scene(box, 420, 170);
        String themeCss = prefs != null && "light".equalsIgnoreCase(prefs.getTheme())
                ? "/com/surya/chat/client/css/theme-light.css"
                : "/com/surya/chat/client/css/theme-dark.css";
        scene.getStylesheets().addAll(
                Objects.requireNonNull(getClass().getResource(themeCss)).toExternalForm(),
                Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/components.css")).toExternalForm()
        );
        dlg.setScene(scene);
        dlg.show();

        final FileTransferService.CancellationToken[] tokenRef = {new FileTransferService.CancellationToken()};
        Runnable startTask = new Runnable() {
            @Override
            public void run() {
                tokenRef[0] = new FileTransferService.CancellationToken();
                var tok = tokenRef[0];
                errLbl.setVisible(false);
                errLbl.setManaged(false);
                retryBtn.setVisible(false);
                retryBtn.setManaged(false);
                bar.setProgress(0);
                fileTransferService.downloadToFile(att.id(), dest, p -> {
                    if (!tok.isCancelled()) {
                        bar.setProgress(p);
                    }
                }, tok).whenComplete((path, err) -> Platform.runLater(() -> {
                    if (err == null) {
                        dlg.close();
                    } else {
                        Throwable cause = err.getCause() != null ? err.getCause() : err;
                        errLbl.setText(cause.getMessage() != null ? cause.getMessage() : "Download failed");
                        errLbl.setVisible(true);
                        errLbl.setManaged(true);
                        retryBtn.setVisible(true);
                        retryBtn.setManaged(true);
                    }
                }));
            }
        };
        cancelBtn.setOnAction(e -> {
            tokenRef[0].cancel();
            dlg.close();
        });
        retryBtn.setOnAction(e -> startTask.run());
        dlg.setOnCloseRequest(e -> tokenRef[0].cancel());
        startTask.run();
    }

    @FXML
    private void onCancelComposeMode() {
        clearComposeMode();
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
    private void onJoinByCode() {
        if (chatService == null) {
            return;
        }
        Window owner = settingsButton.getScene() != null ? settingsButton.getScene().getWindow() : null;
        NewGroupDialog.showJoinByCode(owner, prefs.getTheme(), chatService::joinGroupByCode);
    }

    @FXML
    private void onOpenGroupInfo() {
        Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
        if (active == null || active.getType() != Type.GROUP || chatService == null) {
            return;
        }
        Window owner = settingsButton.getScene() != null ? settingsButton.getScene().getWindow() : null;
        GroupInfoDialog.show(owner, prefs.getTheme(), active, sessionState.getCurrentUsername(), chatService, this::jumpToMessage);
    }

    @FXML
    private void onPinnedBannerClick() {
        Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
        if (active == null || active.getPins().isEmpty()) {
            return;
        }
        jumpToMessage(active.getPins().get(0).messageId());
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
            SettingsDialog.show(owner, prefs, onThemeChanged, enabled -> {
                if (chatService != null) {
                    chatService.setSendReadReceipts(enabled);
                }
            }, chatService, sessionState);
            if (sessionState != null) {
                sessionState.setFilePort(prefs.getFilePort());
            }
        });

        MenuItem logoutItem = new MenuItem("Log out");
        logoutItem.setOnAction(e -> {
            stopTypingNow();
            clearComposeMode();
            onRemovePendingAttachment();
            if (fileTransferService != null) {
                fileTransferService.shutdown();
            }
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

    @FXML
    private void onRetryHistory() {
        Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
        if (active != null && chatService != null) {
            chatService.retryHistory(active, HISTORY_LIMIT);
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
        updateTlsIndicator();
        messageInputField.setDisable(false);
        sendButton.setDisable(false);
    }

    private void clearErrorNotice() {
        errorNoticeLabel.setText("");
        errorNoticeLabel.setVisible(false);
        errorNoticeLabel.setManaged(false);
    }

    private void updateTlsIndicator() {
        if (footerTlsLabel == null) {
            return;
        }
        boolean tls = sessionState != null && sessionState.isTlsEnabled();
        footerTlsLabel.getStyleClass().removeAll("footer-tls-encrypted", "footer-tls-plain");
        if (tls) {
            footerTlsLabel.setText("🔒 encrypted");
            footerTlsLabel.getStyleClass().add("footer-tls-encrypted");
        } else {
            footerTlsLabel.setText("not encrypted");
            footerTlsLabel.getStyleClass().add("footer-tls-plain");
        }
    }

    private void clearSelectedConversation() {
        clearComposeMode();
        detachHistoryErrorListener();
        updateHistoryRetryBanner("");
        emptyStatePane.setVisible(true);
        emptyStatePane.setManaged(true);
        activeChatPane.setVisible(false);
        activeChatPane.setManaged(false);
        headerAvatar.setVisible(false);
        headerAvatar.setManaged(false);
        headerHashLabel.setVisible(false);
        headerHashLabel.setManaged(false);
        if (blockUserButton != null) {
            blockUserButton.setVisible(false);
            blockUserButton.setManaged(false);
        }
        if (inChatSearchContainer != null) {
            inChatSearchContainer.setVisible(false);
            inChatSearchContainer.setManaged(false);
        }
        if (inChatSearchResultsList != null) {
            inChatSearchResultsList.setVisible(false);
            inChatSearchResultsList.setManaged(false);
        }
        if (groupInfoButton != null) {
            groupInfoButton.setVisible(false);
            groupInfoButton.setManaged(false);
        }
        leaveGroupButton.setVisible(false);
        leaveGroupButton.setManaged(false);
        updatePinnedBanner();
        headerNameLabel.setText("Select a conversation");
        headerStatusLabel.setText("Choose a user or press Enter in search");
        headerStatusLabel.getStyleClass().removeAll("header-status-online", "header-status-offline");
        headerStatusLabel.getStyleClass().add("header-status-offline");
        messageListView.setItems(null);
    }

    private void selectConversation(Conversation conversation) {
        stopTypingNow();
        clearComposeMode();
        detachHistoryErrorListener();
        observedHistoryConv = conversation;
        lastMarkedReadId = -1L;
        conversation.historyErrorProperty().addListener(historyErrorListener);
        conversation.typingTextProperty().addListener(headerTypingListener);
        conversation.displayNameProperty().addListener(headerNameListener);
        conversation.getPins().addListener(pinsListener);
        updateHistoryRetryBanner(conversation.getHistoryError());
        emptyStatePane.setVisible(false);
        emptyStatePane.setManaged(false);
        activeChatPane.setVisible(true);
        activeChatPane.setManaged(true);
        clearErrorNotice();
        conversation.setUnreadCount(0);
        sessionState.setSelectedConversation(conversation);
        updatePinnedBanner();

        boolean isDirect = conversation.getType() == Type.DIRECT;
        headerAvatar.setVisible(isDirect);
        headerAvatar.setManaged(isDirect);
        headerHashLabel.setVisible(!isDirect);
        headerHashLabel.setManaged(!isDirect);
        if (blockUserButton != null) {
            blockUserButton.setVisible(isDirect);
            blockUserButton.setManaged(isDirect);
        }
        if (inChatSearchContainer != null) {
            inChatSearchContainer.setVisible(false);
            inChatSearchContainer.setManaged(false);
        }
        if (inChatSearchResultsList != null) {
            inChatSearchResultsList.setVisible(false);
            inChatSearchResultsList.setManaged(false);
        }
        updateBlockedBanner(conversation);
        if (groupInfoButton != null) {
            groupInfoButton.setVisible(!isDirect);
            groupInfoButton.setManaged(!isDirect);
        }
        leaveGroupButton.setVisible(!isDirect);
        leaveGroupButton.setManaged(!isDirect);
        if (!isDirect && chatService != null) {
            chatService.requestGroupMembers(conversation.getId());
            chatService.requestGroupPins(conversation.getId());
        }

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
                    boolean bulkOrInitialLoad = change.getAddedSize() > 1 || change.getAddedSize() == conversation.getMessages().size();
                    if (shouldScroll || addedOutgoing || bulkOrInitialLoad) {
                        scheduleScrollToBottom(conversation);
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

        if (chatService != null) {
            chatService.requestHistoryIfNeeded(conversation, HISTORY_LIMIT);
        }

        if (!conversation.getMessages().isEmpty()) {
            scheduleScrollToBottom(conversation);
        } else {
            Platform.runLater(this::tryMarkVisibleRead);
        }
    }

    private void scheduleScrollToBottom(Conversation conversation) {
        Runnable scrollTask = () -> {
            if (observedConversation != conversation || messageListView == null) {
                return;
            }
            if (activeChatPane != null) {
                activeChatPane.applyCss();
                activeChatPane.layout();
            }
            messageListView.applyCss();
            messageListView.layout();
            int size = conversation.getMessages().size();
            if (size > 0) {
                messageListView.scrollTo(size - 1);
            }
            tryMarkVisibleRead();
        };
        Platform.runLater(() -> {
            scrollTask.run();
            Platform.runLater(scrollTask);
        });
    }

    private void updateHeaderStatus(Conversation conversation) {
        headerStatusLabel.getStyleClass().removeAll("header-status-online", "header-status-offline", "header-status-typing");
        if (conversation.getType() == Type.DIRECT) {
            AvatarFactory.applyAvatar(headerAvatar, headerAvatarLetter, conversation.getId());
        }
        String typing = conversation.getTypingText();
        if (typing != null && !typing.isEmpty()) {
            headerStatusLabel.setText(typing);
            headerStatusLabel.getStyleClass().add("header-status-typing");
            return;
        }
        if (conversation.getType() == Type.DIRECT) {
            boolean blocked = sessionState != null && sessionState.getBlockedUsers().contains(conversation.getId());
            boolean online = !blocked && conversation.isOnline();
            if (online) {
                headerStatusLabel.setText("online");
                headerStatusLabel.getStyleClass().add("header-status-online");
            } else if (!blocked && conversation.getLastSeenText() != null && !conversation.getLastSeenText().isEmpty()) {
                headerStatusLabel.setText(conversation.getLastSeenText());
                headerStatusLabel.getStyleClass().add("header-status-offline");
            } else {
                headerStatusLabel.setText("offline");
                headerStatusLabel.getStyleClass().add("header-status-offline");
            }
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

    private void startReply(ChatMessage message) {
        if (message == null || message.daySeparator() || message.messageId() <= 0 || message.deleted()) {
            return;
        }
        editTarget = null;
        editConversation = null;
        replyTarget = message;
        if (composeModeTitle != null) {
            composeModeTitle.setText("Replying to " + message.sender());
        }
        if (composeModePreview != null) {
            composeModePreview.setText(truncateOneLine(message.text()));
        }
        setComposeModeVisible(true);
        messageInputField.requestFocus();
    }

    private void startEdit(ChatMessage message) {
        if (message == null || message.incoming() || message.daySeparator() || message.deleted() || message.messageId() <= 0) {
            return;
        }
        replyTarget = null;
        editTarget = message;
        editConversation = sessionState != null ? sessionState.getSelectedConversation() : null;
        if (composeModeTitle != null) {
            composeModeTitle.setText("Editing message");
        }
        if (composeModePreview != null) {
            composeModePreview.setText(truncateOneLine(message.text()));
        }
        setComposeModeVisible(true);
        messageInputField.setText(message.text());
        messageInputField.requestFocus();
        messageInputField.positionCaret(message.text().length());
    }

    private void clearComposeMode() {
        boolean wasEditing = editTarget != null;
        replyTarget = null;
        editTarget = null;
        editConversation = null;
        setComposeModeVisible(false);
        if (wasEditing && messageInputField != null) {
            messageInputField.clear();
        }
    }

    private void setComposeModeVisible(boolean visible) {
        if (composeModeBar != null) {
            composeModeBar.setVisible(visible);
            composeModeBar.setManaged(visible);
        }
    }

    private void requestDelete(ChatMessage message) {
        if (message == null || message.incoming() || message.daySeparator() || message.deleted() || message.messageId() <= 0) {
            return;
        }
        Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
        if (active == null || chatService == null) {
            return;
        }
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.setTitle("Delete message");
        alert.setHeaderText("Delete this message?");
        alert.setContentText("This will remove the message text for everyone in the conversation.");
        if (messageListView != null && messageListView.getScene() != null) {
            alert.initOwner(messageListView.getScene().getWindow());
        }
        Optional<ButtonType> result = alert.showAndWait();
        if (result.isPresent() && result.get() == ButtonType.OK) {
            if (editTarget != null && editTarget.messageId() == message.messageId()) {
                clearComposeMode();
            }
            chatService.deleteMessage(active, message);
        }
    }

    private void jumpToMessage(long messageId) {
        Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
        if (active == null || messageListView == null) {
            return;
        }
        for (int i = 0; i < active.getMessages().size(); i++) {
            ChatMessage m = active.getMessages().get(i);
            if (!m.daySeparator() && m.messageId() == messageId) {
                messageListView.scrollTo(i);
                messageListView.getSelectionModel().select(i);
                highlightedMessageId = messageId;
                messageListView.refresh();
                if (highlightTimer != null) {
                    highlightTimer.stop();
                }
                highlightTimer = new PauseTransition(Duration.seconds(1.5));
                highlightTimer.setOnFinished(e -> {
                    highlightedMessageId = -1L;
                    messageListView.refresh();
                });
                highlightTimer.play();
                return;
            }
        }
    }

    private void detachHistoryErrorListener() {
        if (observedHistoryConv != null) {
            observedHistoryConv.historyErrorProperty().removeListener(historyErrorListener);
            observedHistoryConv.typingTextProperty().removeListener(headerTypingListener);
            observedHistoryConv.displayNameProperty().removeListener(headerNameListener);
            observedHistoryConv.getPins().removeListener(pinsListener);
            observedHistoryConv = null;
        }
    }

    private void updatePinnedBanner() {
        if (pinnedBanner == null) {
            return;
        }
        Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
        boolean show = active != null && active.getType() == Type.GROUP && !active.getPins().isEmpty();
        boolean wasVisible = pinnedBanner.isVisible();
        boolean shouldKeepBottom = wasVisible != show && active != null && isScrolledNearBottom();
        pinnedBanner.setVisible(show);
        pinnedBanner.setManaged(show);
        if (show && pinnedBannerLabel != null) {
            var latest = active.getPins().get(0);
            pinnedBannerLabel.setText(latest.sender() + ": " + truncateOneLine(latest.preview()));
        }
        if (shouldKeepBottom) {
            scheduleScrollToBottom(active);
        }
    }

    private void stopTypingNow() {
        if (typingStopTimer != null) {
            typingStopTimer.stop();
        }
        if (typingActiveConv != null && chatService != null) {
            chatService.sendTyping(typingActiveConv, false);
        }
        typingActiveConv = null;
    }

    private void attachReadHooksIfReady() {
        if (readHooksAttached || messageListView == null || messageListView.getScene() == null) {
            return;
        }
        Window w = messageListView.getScene().getWindow();
        if (w == null) {
            messageListView.getScene().windowProperty().addListener((obs, o, nw) -> {
                if (nw != null) {
                    attachWindowAndScrollListeners(nw);
                }
            });
        } else {
            attachWindowAndScrollListeners(w);
        }
        readHooksAttached = true;
    }

    private void attachWindowAndScrollListeners(Window w) {
        w.focusedProperty().addListener((obs, o, focused) -> {
            if (Boolean.TRUE.equals(focused)) {
                tryMarkVisibleRead();
            }
        });
        for (Node node : messageListView.lookupAll(".scroll-bar")) {
            if (node instanceof ScrollBar sb && sb.getOrientation() == Orientation.VERTICAL) {
                sb.valueProperty().addListener((obs, o, n) -> {
                    if (isScrolledNearBottom()) {
                        tryMarkVisibleRead();
                    }
                });
            }
        }
    }

    private void tryMarkVisibleRead() {
        attachReadHooksIfReady();
        if (chatService == null || sessionState == null) {
            return;
        }
        Conversation active = sessionState.getSelectedConversation();
        if (active == null) {
            return;
        }
        if (messageListView == null || messageListView.getScene() == null || messageListView.getScene().getWindow() == null) {
            return;
        }
        if (!messageListView.getScene().getWindow().isFocused() || !isScrolledNearBottom()) {
            return;
        }
        long newestId = -1L;
        for (int i = active.getMessages().size() - 1; i >= 0; i--) {
            ChatMessage m = active.getMessages().get(i);
            if (!m.daySeparator() && !m.deleted() && m.messageId() > 0) {
                newestId = m.messageId();
                break;
            }
        }
        if (newestId > 0 && newestId > lastMarkedReadId) {
            lastMarkedReadId = newestId;
            chatService.markConversationReadUpTo(active, newestId);
        } else if (active.getUnreadCount() > 0) {
            active.setUnreadCount(0);
        }
    }

    private void updateHistoryRetryBanner(String error) {
        if (historyRetryBanner == null) {
            return;
        }
        boolean show = error != null && !error.isBlank();
        if (show && historyRetryLabel != null) {
            historyRetryLabel.setText("Failed to load history: " + error);
        }
        historyRetryBanner.setVisible(show);
        historyRetryBanner.setManaged(show);
    }

    private ConversationCell createConversationCell() {
        ConversationCell cell = new ConversationCell();
        cell.setOnContextMenuRequested(ev -> {
            Conversation conv = cell.getItem();
            if (conv == null) {
                return;
            }
            ContextMenu menu = new ContextMenu();
            menu.getStyleClass().add("settings-menu");
            MenuItem muteItem = new MenuItem(conv.isMuted() ? "Unmute" : "Mute");
            muteItem.setOnAction(e -> {
                if (chatService != null) {
                    chatService.setConversationSettings(conv, !conv.isMuted(), null);
                }
            });
            MenuItem archiveItem = new MenuItem(conv.isArchived() ? "Unarchive" : "Archive");
            archiveItem.setOnAction(e -> {
                if (chatService != null) {
                    chatService.setConversationSettings(conv, null, !conv.isArchived());
                }
            });
            menu.getItems().addAll(muteItem, archiveItem);
            if (conv.getType() == Type.DIRECT && sessionState != null) {
                boolean isBlocked = sessionState.getBlockedUsers().contains(conv.getId());
                MenuItem blockItem = new MenuItem(isBlocked ? "Unblock " + conv.getId() : "Block " + conv.getId());
                if (!isBlocked) {
                    blockItem.getStyleClass().add("danger-menu-item");
                }
                blockItem.setOnAction(e -> confirmAndToggleBlock(conv.getId()));
                menu.getItems().add(blockItem);
            }
            menu.show(cell, ev.getScreenX(), ev.getScreenY());
        });
        return cell;
    }

    private void setupUserSearchResultsList() {
        if (userSearchResultsList == null) {
            return;
        }
        userSearchResultsList.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(UserSearchItem item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                } else {
                    String label = item.displayName() != null && !item.displayName().isBlank()
                            ? item.displayName() + " (@" + item.username() + ")"
                            : item.username();
                    setText(label + (item.online() ? "  [online]" : ""));
                }
            }
        });
        userSearchResultsList.setOnMouseClicked(ev -> {
            UserSearchItem sel = userSearchResultsList.getSelectionModel().getSelectedItem();
            if (sel != null) {
                openDirectConversationFromSearch(sel.username());
            }
        });
        userSearchResultsList.setOnKeyPressed(ev -> {
            if (ev.getCode() == KeyCode.ENTER) {
                UserSearchItem sel = userSearchResultsList.getSelectionModel().getSelectedItem();
                if (sel != null) {
                    openDirectConversationFromSearch(sel.username());
                }
            }
        });
    }

    private void openDirectConversationFromSearch(String username) {
        if (chatService == null || username == null || username.isBlank()) {
            return;
        }
        Conversation conv = chatService.getOrCreateDirectConversation(
                username, sessionState != null && sessionState.getOnlineUsers().contains(username));
        searchField.clear();
        if (userSearchResultsList != null) {
            userSearchResultsList.setVisible(false);
            userSearchResultsList.setManaged(false);
        }
        selectConversation(conv);
    }

    private void runDebouncedUserSearch() {
        if (chatService == null || searchField == null || userSearchResultsList == null) {
            return;
        }
        String q = searchField.getText() != null ? searchField.getText().trim() : "";
        if (q.length() < 2) {
            userSearchResultsList.setVisible(false);
            userSearchResultsList.setManaged(false);
            return;
        }
        chatService.searchUsers(q, 20).thenAccept(results -> Platform.runLater(() -> {
            userSearchResultsList.getItems().setAll(results);
            boolean show = !results.isEmpty();
            userSearchResultsList.setVisible(show);
            userSearchResultsList.setManaged(show);
        }));
    }

    private void setupInChatSearchResultsList() {
        if (inChatSearchResultsList == null) {
            return;
        }
        inChatSearchResultsList.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(MessageSearchItem item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                } else {
                    setText(item.sender() + ": " + truncateOneLine(item.snippet()));
                }
            }
        });
        inChatSearchResultsList.setOnMouseClicked(ev -> {
            MessageSearchItem sel = inChatSearchResultsList.getSelectionModel().getSelectedItem();
            if (sel != null) {
                jumpToMessageOrLoadHistory(sel.messageId());
            }
        });
    }

    private void jumpToMessageOrLoadHistory(long messageId) {
        Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
        if (active == null) {
            return;
        }
        boolean found = active.getMessages().stream().anyMatch(m -> !m.daySeparator() && m.messageId() == messageId);
        if (found) {
            jumpToMessage(messageId);
        } else if (chatService != null) {
            active.setHistoryLoaded(false);
            chatService.requestHistoryIfNeeded(active, 200);
            PauseTransition wait = new PauseTransition(Duration.millis(400));
            wait.setOnFinished(e -> jumpToMessage(messageId));
            wait.play();
        }
    }

    private void refreshArchivedAndFilters() {
        if (sessionState == null) {
            return;
        }
        if (filteredDirect != null) {
            String filter = searchField != null && searchField.getText() != null
                    ? searchField.getText().trim().toLowerCase() : "";
            filteredDirect.setPredicate(conv -> !conv.isArchived() && (filter.isEmpty() || conv.getId().toLowerCase().contains(filter)));
        }
        if (filteredGroups != null) {
            String filter = searchField != null && searchField.getText() != null
                    ? searchField.getText().trim().toLowerCase() : "";
            filteredGroups.setPredicate(conv -> !conv.isArchived() && (filter.isEmpty() || conv.getId().toLowerCase().contains(filter)));
        }
        archivedItems.clear();
        for (Conversation c : sessionState.getDirectConversations()) {
            if (c.isArchived()) archivedItems.add(c);
        }
        for (Conversation c : sessionState.getGroupConversations()) {
            if (c.isArchived()) archivedItems.add(c);
        }
        if (archivedSection != null && archivedToggleButton != null) {
            boolean hasArchived = !archivedItems.isEmpty();
            archivedSection.setVisible(hasArchived);
            archivedSection.setManaged(hasArchived);
            archivedToggleButton.setText((archivedExpanded ? "v " : "> ") + "ARCHIVED (" + archivedItems.size() + ")");
            if (archivedListView != null) {
                boolean showList = hasArchived && archivedExpanded;
                archivedListView.setVisible(showList);
                archivedListView.setManaged(showList);
            }
        }
    }

    @FXML
    private void onToggleArchived() {
        archivedExpanded = !archivedExpanded;
        refreshArchivedAndFilters();
    }

    @FXML
    private void onToggleInChatSearch() {
        if (inChatSearchContainer == null) {
            return;
        }
        boolean show = !inChatSearchContainer.isVisible();
        inChatSearchContainer.setVisible(show);
        inChatSearchContainer.setManaged(show);
        if (!show) {
            if (inChatSearchResultsList != null) {
                inChatSearchResultsList.setVisible(false);
                inChatSearchResultsList.setManaged(false);
            }
        } else if (inChatSearchField != null) {
            inChatSearchField.requestFocus();
        }
    }

    @FXML
    private void onExecuteInChatSearch() {
        Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
        if (active == null || chatService == null || inChatSearchField == null) {
            return;
        }
        String q = inChatSearchField.getText() != null ? inChatSearchField.getText().trim() : "";
        if (q.length() < 2) {
            showErrorNotice("Enter at least 2 characters to search.");
            return;
        }
        String protoConv = active.getType() == Type.GROUP ? "group:" + active.getId() : "user:" + active.getId();
        String from = searchFromDateField != null ? searchFromDateField.getText() : null;
        String to = searchToDateField != null ? searchToDateField.getText() : null;
        chatService.searchMessages(protoConv, q, from, to, 50, null).thenAccept(results -> Platform.runLater(() -> {
            if (inChatSearchResultsList != null) {
                inChatSearchResultsList.getItems().setAll(results);
                inChatSearchResultsList.setVisible(true);
                inChatSearchResultsList.setManaged(true);
            }
        }));
    }

    @FXML
    private void onToggleBlockUser() {
        Conversation active = sessionState != null ? sessionState.getSelectedConversation() : null;
        if (active != null && active.getType() == Type.DIRECT) {
            confirmAndToggleBlock(active.getId());
        }
    }

    private void confirmAndToggleBlock(String username) {
        if (sessionState == null || chatService == null || username == null) {
            return;
        }
        boolean currentlyBlocked = sessionState.getBlockedUsers().contains(username);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.setTitle(currentlyBlocked ? "Unblock user" : "Block user");
        alert.setHeaderText((currentlyBlocked ? "Unblock " : "Block ") + username + "?");
        alert.setContentText(currentlyBlocked
                ? "You will be able to exchange direct messages again."
                : "They will not be able to message you or see your online status.");
        if (activeChatPane != null && activeChatPane.getScene() != null) {
            alert.initOwner(activeChatPane.getScene().getWindow());
        }
        Optional<ButtonType> res = alert.showAndWait();
        if (res.isPresent() && res.get() == ButtonType.OK) {
            if (currentlyBlocked) {
                chatService.unblockUser(username);
            } else {
                chatService.blockUser(username);
            }
        }
    }

    private void updateBlockedBanner(Conversation conversation) {
        if (blockedBanner == null || inputBar == null) {
            return;
        }
        boolean isBlockedDirect = conversation != null
                && conversation.getType() == Type.DIRECT
                && sessionState != null
                && sessionState.getBlockedUsers().contains(conversation.getId());
        blockedBanner.setVisible(isBlockedDirect);
        blockedBanner.setManaged(isBlockedDirect);
        if (isBlockedDirect && blockedBannerLabel != null) {
            blockedBannerLabel.setText("You blocked " + conversation.getId() + ". Unblock to send messages");
        }
        inputBar.setVisible(!isBlockedDirect);
        inputBar.setManaged(!isBlockedDirect);
        if (blockUserButton != null) {
            blockUserButton.setText(isBlockedDirect ? "Unblock" : "Block");
        }
    }

    private static String truncateOneLine(String text) {
        if (text == null) {
            return "";
        }
        String flat = text.replace('\r', ' ').replace('\n', ' ').trim();
        return flat.length() <= 80 ? flat : flat.substring(0, 77) + "...";
    }
}
