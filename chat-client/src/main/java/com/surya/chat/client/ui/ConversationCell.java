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
    private final Circle statusDot = new Circle(4);
    private final Label unreadBadge = new Label();

    private Conversation boundConversation;
    private final ChangeListener<Boolean> onlineListener = (obs, o, n) -> updateOnlineDot(n);
    private final ChangeListener<Number> unreadListener = (obs, o, n) -> updateUnreadBadge(n.intValue());
    private final ChangeListener<String> previewListener = (obs, o, n) -> updatePreview(n);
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
        unreadBadge.getStyleClass().add("unread-badge");
        bottomRow.setAlignment(Pos.CENTER_LEFT);
        bottomRow.getChildren().addAll(previewLabel, bottomSpacer, statusDot, unreadBadge);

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
        updatePreview(item.getLastMessagePreview());
        timeLabel.setText(item.getLastMessageTime());

        item.unreadCountProperty().addListener(unreadListener);
        item.lastMessagePreviewProperty().addListener(previewListener);
        item.lastMessageTimeProperty().addListener(timeListener);

        setGraphic(root);
        setText(null);
    }

    private void updateOnlineDot(boolean online) {
        statusDot.getStyleClass().removeAll("status-dot-online", "status-dot-offline");
        statusDot.getStyleClass().add(online ? "status-dot-online" : "status-dot-offline");
    }

    private void updateUnreadBadge(int count) {
        boolean show = count > 0;
        unreadBadge.setVisible(show);
        unreadBadge.setManaged(show);
        if (show) {
            unreadBadge.setText(String.valueOf(count));
        }
    }

    private void updatePreview(String preview) {
        boolean hasPreview = preview != null && !preview.isEmpty();
        previewLabel.setText(hasPreview ? preview : "");
        previewLabel.setVisible(hasPreview);
        previewLabel.setManaged(hasPreview);
    }

    private void unbindPrevious() {
        if (boundConversation != null) {
            boundConversation.onlineProperty().removeListener(onlineListener);
            boundConversation.unreadCountProperty().removeListener(unreadListener);
            boundConversation.lastMessagePreviewProperty().removeListener(previewListener);
            boundConversation.lastMessageTimeProperty().removeListener(timeListener);
            boundConversation = null;
        }
    }
}
