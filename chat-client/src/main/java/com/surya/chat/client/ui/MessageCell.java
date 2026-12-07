package com.surya.chat.client.ui;

import com.surya.chat.client.model.ChatMessage;
import com.surya.chat.client.util.TimeFormat;
import javafx.animation.FadeTransition;
import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Custom {@link ListCell} rendering day separators and incoming/outgoing chat bubbles
 * with a subtle 150 ms fade-in for newly arrived messages.
 */
public class MessageCell extends ListCell<ChatMessage> {

    private final Set<ChatMessage> alreadyAnimated = Collections.newSetFromMap(new IdentityHashMap<>());

    private final HBox separatorRow = new HBox();
    private final Label separatorPill = new Label();

    private final HBox messageRow = new HBox();
    private final VBox bubbleColumn = new VBox(4);
    private final Label senderLabel = new Label();
    private final Label bubbleLabel = new Label();
    private final Label timeLabel = new Label();

    public MessageCell() {
        separatorRow.setAlignment(Pos.CENTER);
        separatorRow.getStyleClass().add("day-separator-row");
        separatorPill.getStyleClass().add("day-separator-pill");
        separatorRow.getChildren().add(separatorPill);

        senderLabel.getStyleClass().add("message-sender");
        bubbleLabel.setWrapText(true);
        timeLabel.getStyleClass().add("message-timestamp");
        bubbleColumn.getChildren().addAll(senderLabel, bubbleLabel, timeLabel);
        messageRow.getChildren().add(bubbleColumn);

        getStyleClass().add("message-cell");
    }

    @Override
    protected void updateItem(ChatMessage item, boolean empty) {
        super.updateItem(item, empty);
        if (empty || item == null) {
            setGraphic(null);
            setText(null);
            return;
        }

        if (item.daySeparator()) {
            separatorPill.setText(item.text());
            setGraphic(separatorRow);
            setText(null);
            return;
        }

        if (getListView() != null && !bubbleLabel.maxWidthProperty().isBound()) {
            bubbleLabel.maxWidthProperty().bind(
                    Bindings.max(240, getListView().widthProperty().multiply(0.62))
            );
        }

        boolean showSender = item.showSender();
        senderLabel.setVisible(showSender);
        senderLabel.setManaged(showSender);
        if (showSender) {
            senderLabel.setText(item.sender());
        }

        bubbleLabel.setText(item.text());
        timeLabel.setText(TimeFormat.formatMessageTime(item.timestamp()));

        bubbleLabel.getStyleClass().removeAll("bubble-incoming", "bubble-outgoing");
        if (item.incoming()) {
            bubbleLabel.getStyleClass().add("bubble-incoming");
            messageRow.setAlignment(Pos.CENTER_LEFT);
            bubbleColumn.setAlignment(Pos.CENTER_LEFT);
        } else {
            bubbleLabel.getStyleClass().add("bubble-outgoing");
            messageRow.setAlignment(Pos.CENTER_RIGHT);
            bubbleColumn.setAlignment(Pos.CENTER_RIGHT);
        }

        if (item.animate() && alreadyAnimated.add(item)) {
            bubbleColumn.setOpacity(0.0);
            FadeTransition fade = new FadeTransition(Duration.millis(150), bubbleColumn);
            fade.setFromValue(0.0);
            fade.setToValue(1.0);
            fade.play();
        } else {
            bubbleColumn.setOpacity(1.0);
        }

        setGraphic(messageRow);
        setText(null);
    }
}
