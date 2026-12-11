package com.surya.chat.client.ui;

import com.surya.chat.client.model.Conversation;
import com.surya.chat.client.util.AvatarFactory;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.OverrunStyle;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import javafx.scene.shape.SVGPath;

/**
 * Custom {@link ListCell} for sidebar DM and group conversations, showing
 * avatar/hash, name, last-message preview, timestamp, online dot, and unread badge.
 */
public class ConversationCell extends ListCell<Conversation> {

    private final HBox root = new HBox(10);
    private final StackPane avatarContainer = new StackPane();
    private final Label avatarLetter = new Label();
    private final Label hashPrefix = new Label("#");

    private final VBox textColumn = new VBox(2);
    private final HBox topRow = new HBox(6);
    private final Label nameLabel = new Label();
    private final Region topSpacer = new Region();
    private final Label timeLabel = new Label();

    private final HBox bottomRow = new HBox(6);
    private final Label previewLabel = new Label();
    private final Region bottomSpacer = new Region();
    private final Label mutedBadge = new Label("muted");
    private final Circle statusDot = new Circle(4);
    private final Label unreadBadge = new Label();

    private Conversation boundConversation;
    private final ChangeListener<Boolean> onlineListener = (obs, o, n) -> updateOnlineDot(n);
    private final ChangeListener<Boolean> mutedListener = (obs, o, n) -> updateMutedState(n);
    private final ChangeListener<String> displayNameListener = (obs, o, n) -> nameLabel.setText(n != null ? n : "");
    private final ChangeListener<Number> unreadListener = (obs, o, n) -> updateUnreadBadge(n.intValue());
    private final ChangeListener<String> previewListener = (obs, o, n) -> updatePreview();
    private final ChangeListener<String> typingListener = (obs, o, n) -> updatePreview();
    private final ChangeListener<String> timeListener = (obs, o, n) -> timeLabel.setText(n != null ? n : "");

    public ConversationCell() {
        root.setAlignment(Pos.CENTER_LEFT);
        root.getStyleClass().add("conversation-row");

        avatarContainer.setMinSize(32, 32);
        avatarContainer.setPrefSize(32, 32);
        avatarContainer.setMaxSize(32, 32);
        avatarLetter.getStyleClass().add("avatar-letter");
        avatarContainer.getChildren().add(avatarLetter);

        hashPrefix.getStyleClass().add("group-hash");

        nameLabel.getStyleClass().add("conversation-name");
        timeLabel.getStyleClass().add("conversation-time");
        HBox.setHgrow(topSpacer, Priority.ALWAYS);
        topRow.setAlignment(Pos.CENTER_LEFT);
        topRow.getChildren().addAll(nameLabel, topSpacer, timeLabel);

        previewLabel.getStyleClass().add("conversation-preview");
        previewLabel.setTextOverrun(OverrunStyle.ELLIPSIS);
        previewLabel.setMaxWidth(155);
        HBox.setHgrow(bottomSpacer, Priority.ALWAYS);
        mutedBadge.getStyleClass().add("muted-badge");
        mutedBadge.setText("");
        SVGPath muteSvg = new SVGPath();
        muteSvg.setContent("M16.5 12c0-1.77-1.02-3.29-2.5-4.03v2.21l2.45 2.45c.03-.2.05-.41.05-.63zm2.5 0c0 .94-.2 1.82-.54 2.64l1.51 1.51C20.63 14.91 21 13.5 21 12c0-4.28-2.99-7.86-7-8.77v2.06c2.89.86 5 3.54 5 6.71zM4.27 3L3 4.27 7.73 9H3v6h4l5 5v-6.73l4.25 4.25c-.67.52-1.42.93-2.25 1.18v2.06c1.38-.31 2.63-.95 3.69-1.81L19.73 21 21 19.73l-9-9L4.27 3zM12 4L9.91 6.09 12 8.18V4z");
        muteSvg.setScaleX(0.58);
        muteSvg.setScaleY(0.58);
        muteSvg.getStyleClass().add("mute-icon-svg");
        mutedBadge.setGraphic(muteSvg);
        mutedBadge.setVisible(false);
        mutedBadge.setManaged(false);
        unreadBadge.getStyleClass().add("unread-badge");
        bottomRow.setAlignment(Pos.CENTER_LEFT);
        bottomRow.getChildren().addAll(previewLabel, bottomSpacer, mutedBadge, statusDot, unreadBadge);

        HBox.setHgrow(textColumn, Priority.ALWAYS);
        textColumn.getChildren().addAll(topRow, bottomRow);

        root.getChildren().addAll(avatarContainer, hashPrefix, textColumn);
        getStyleClass().add("conversation-cell");
    }

    @Override
    protected void updateItem(Conversation item, boolean empty) {
        super.updateItem(item, empty);
        unbindPrevious();

        if (empty || item == null) {
            setGraphic(null);
            setText(null);
            return;
        }

        boundConversation = item;
        nameLabel.setText(item.getId());

        boolean isDirect = item.getType() == Conversation.Type.DIRECT;
        avatarContainer.setVisible(isDirect);
        avatarContainer.setManaged(isDirect);
        statusDot.setVisible(isDirect);
        statusDot.setManaged(isDirect);

        hashPrefix.setVisible(!isDirect);
        hashPrefix.setManaged(!isDirect);

        if (isDirect) {
            AvatarFactory.applyAvatar(avatarContainer, avatarLetter, item.getId());
            updateOnlineDot(item.isOnline());
            item.onlineProperty().addListener(onlineListener);
        }

        updateUnreadBadge(item.getUnreadCount());
        updateMutedState(item.isMuted());
        updatePreview();
        timeLabel.setText(item.getLastMessageTime());

        item.displayNameProperty().addListener(displayNameListener);
        item.mutedProperty().addListener(mutedListener);
        item.unreadCountProperty().addListener(unreadListener);
        item.lastMessagePreviewProperty().addListener(previewListener);
        item.typingTextProperty().addListener(typingListener);
        item.lastMessageTimeProperty().addListener(timeListener);

        setGraphic(root);
        setText(null);
    }

    private void updateOnlineDot(boolean online) {
        statusDot.getStyleClass().removeAll("status-dot-online", "status-dot-offline");
        statusDot.getStyleClass().add(online ? "status-dot-online" : "status-dot-offline");
    }

    private void updateMutedState(boolean muted) {
        mutedBadge.setVisible(muted);
        mutedBadge.setManaged(muted);
        if (muted) {
            unreadBadge.setVisible(false);
            unreadBadge.setManaged(false);
        } else if (boundConversation != null) {
            updateUnreadBadge(boundConversation.getUnreadCount());
        }
    }

    private void updateUnreadBadge(int count) {
        boolean muted = boundConversation != null && boundConversation.isMuted();
        boolean show = !muted && count > 0;
        unreadBadge.setVisible(show);
        unreadBadge.setManaged(show);
        if (show) {
            unreadBadge.setText(String.valueOf(count));
        }
    }

    private void updatePreview() {
        previewLabel.getStyleClass().removeAll("conversation-preview-empty", "conversation-preview-typing");
        if (boundConversation != null && boundConversation.getTypingText() != null
                && !boundConversation.getTypingText().isEmpty()) {
            String typingPreview = boundConversation.getType() == Conversation.Type.GROUP
                    ? boundConversation.getTypingText()
                    : "typing...";
            previewLabel.setText(typingPreview);
            previewLabel.getStyleClass().add("conversation-preview-typing");
        } else {
            String preview = boundConversation != null ? boundConversation.getLastMessagePreview() : "";
            boolean hasPreview = preview != null && !preview.isEmpty();
            if (hasPreview) {
                previewLabel.setText(preview);
            } else {
                previewLabel.setText("No messages yet");
                previewLabel.getStyleClass().add("conversation-preview-empty");
            }
        }
        previewLabel.setVisible(true);
        previewLabel.setManaged(true);
    }

    private void unbindPrevious() {
        if (boundConversation != null) {
            boundConversation.displayNameProperty().removeListener(displayNameListener);
            boundConversation.mutedProperty().removeListener(mutedListener);
            boundConversation.onlineProperty().removeListener(onlineListener);
            boundConversation.unreadCountProperty().removeListener(unreadListener);
            boundConversation.lastMessagePreviewProperty().removeListener(previewListener);
            boundConversation.typingTextProperty().removeListener(typingListener);
            boundConversation.lastMessageTimeProperty().removeListener(timeListener);
            boundConversation = null;
        }
    }
}
