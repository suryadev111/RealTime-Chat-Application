package com.surya.chat.client.ui;

import com.surya.chat.client.model.ChatMessage;
import com.surya.chat.client.net.ServerMessage.AttachmentItem;
import com.surya.chat.client.service.FileTransferService;
import com.surya.chat.client.util.EmojiAssets;
import com.surya.chat.client.util.TimeFormat;
import javafx.animation.FadeTransition;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Bounds;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.SVGPath;
import javafx.stage.Popup;
import javafx.util.Duration;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.LongPredicate;
import java.util.function.LongSupplier;

/**
 * Custom {@link ListCell} rendering day separators and incoming/outgoing chat bubbles
 * with optional reply quotes, edited indicator, deleted state, and context actions.
 */
public class MessageCell extends ListCell<ChatMessage> {

    public interface ActionListener {
        void onReply(ChatMessage message);

        void onEdit(ChatMessage message);

        void onDelete(ChatMessage message);

        void onJumpToMessage(long messageId);

        default void onReact(ChatMessage message, String emoji, boolean on) {
        }

        default void onPin(ChatMessage message, boolean pin) {
        }

        default void onOpenAttachment(ChatMessage message) {
        }

        default void onDownloadAttachment(ChatMessage message) {
        }
    }

    private final Set<ChatMessage> alreadyAnimated = Collections.newSetFromMap(new IdentityHashMap<>());
    private final ActionListener actionListener;
    private final LongSupplier highlightedIdSupplier;
    private final BooleanSupplier isGroupAdminSupplier;
    private final LongPredicate isPinnedPredicate;
    private final Function<String, CompletableFuture<Image>> thumbLoader;

    private final HBox separatorRow = new HBox();
    private final Label separatorPill = new Label();

    private final HBox messageRow = new HBox(6);
    private final VBox bubbleColumn = new VBox(4);
    private final Label senderLabel = new Label();

    private final VBox bubbleCard = new VBox(4);
    private final VBox quoteBox = new VBox(2);
    private final Label quoteAuthorLabel = new Label();
    private final Label quotePreviewLabel = new Label();
    private final VBox attachmentBox = new VBox(6);
    private final ImageView attachmentImageView = new ImageView();
    private final Label attachmentImageMeta = new Label();
    private final HBox fileChipBox = new HBox(8);
    private final Label fileChipName = new Label();
    private final Label fileChipSize = new Label();
    private final Button fileDownloadBtn = new Button("Download");
    private final Label bubbleLabel = new Label();
    private final Button reactTriggerBtn = new Button("+");
    private final HBox bubbleAndTriggerRow = new HBox(6);
    private final FlowPane reactionsPane = new FlowPane(4, 4);

    private final HBox metaRow = new HBox(6);
    private final Label timeLabel = new Label();
    private final HBox ticksBox = new HBox(-5);
    private final SVGPath tick1 = new SVGPath();
    private final SVGPath tick2 = new SVGPath();
    private final Tooltip ticksTooltip = new Tooltip();
    private final Label editedLabel = new Label("edited");

    public MessageCell() {
        this(null, () -> -1L);
    }

    public MessageCell(ActionListener actionListener, LongSupplier highlightedIdSupplier) {
        this(actionListener, highlightedIdSupplier, () -> false, id -> false);
    }

    public MessageCell(
            ActionListener actionListener,
            LongSupplier highlightedIdSupplier,
            BooleanSupplier isGroupAdminSupplier,
            LongPredicate isPinnedPredicate) {
        this(actionListener, highlightedIdSupplier, isGroupAdminSupplier, isPinnedPredicate, null);
    }

    public MessageCell(
            ActionListener actionListener,
            LongSupplier highlightedIdSupplier,
            BooleanSupplier isGroupAdminSupplier,
            LongPredicate isPinnedPredicate,
            Function<String, CompletableFuture<Image>> thumbLoader) {
        this.actionListener = actionListener;
        this.highlightedIdSupplier = highlightedIdSupplier != null ? highlightedIdSupplier : () -> -1L;
        this.isGroupAdminSupplier = isGroupAdminSupplier != null ? isGroupAdminSupplier : () -> false;
        this.isPinnedPredicate = isPinnedPredicate != null ? isPinnedPredicate : id -> false;
        this.thumbLoader = thumbLoader;

        separatorRow.setAlignment(Pos.CENTER);
        separatorRow.getStyleClass().add("day-separator-row");
        separatorPill.getStyleClass().add("day-separator-pill");
        separatorRow.getChildren().add(separatorPill);

        senderLabel.getStyleClass().add("message-sender");

        quoteAuthorLabel.getStyleClass().add("reply-quote-author");
        quotePreviewLabel.getStyleClass().add("reply-quote-preview");
        quotePreviewLabel.setWrapText(true);
        quoteBox.getStyleClass().add("reply-quote-box");
        quoteBox.getChildren().addAll(quoteAuthorLabel, quotePreviewLabel);
        quoteBox.setOnMouseClicked(e -> {
            ChatMessage item = getItem();
            if (item != null && item.replyTo() != null && this.actionListener != null) {
                this.actionListener.onJumpToMessage(item.replyTo().messageId());
            }
        });

        attachmentImageView.setFitWidth(240);
        attachmentImageView.setFitHeight(180);
        attachmentImageView.setPreserveRatio(true);
        attachmentImageView.setSmooth(true);
        Rectangle clip = new Rectangle();
        clip.widthProperty().bind(attachmentImageView.fitWidthProperty());
        clip.heightProperty().bind(attachmentImageView.fitHeightProperty());
        clip.setArcWidth(10);
        clip.setArcHeight(10);
        attachmentImageView.setClip(clip);
        attachmentImageView.getStyleClass().add("attachment-image");
        attachmentImageView.setOnMouseClicked(e -> {
            ChatMessage item = getItem();
            if (item != null && !item.deleted() && item.attachment() != null && this.actionListener != null) {
                this.actionListener.onOpenAttachment(item);
            }
        });
        attachmentImageMeta.getStyleClass().add("attachment-meta");

        SVGPath fileIcon = new SVGPath();
        fileIcon.setContent("M14 2H6c-1.1 0-2 .9-2 2v16c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V8l-6-6zm1 7V3.5L19.5 9H15z");
        fileIcon.getStyleClass().add("attachment-chip-icon");
        fileChipName.getStyleClass().add("attachment-file-name");
        fileChipName.setMaxWidth(170);
        fileChipSize.getStyleClass().add("attachment-meta");
        VBox fileTextCol = new VBox(2, fileChipName, fileChipSize);
        HBox.setHgrow(fileTextCol, Priority.ALWAYS);
        fileDownloadBtn.getStyleClass().add("attachment-download-btn");
        fileDownloadBtn.setOnAction(e -> {
            ChatMessage item = getItem();
            if (item != null && !item.deleted() && item.attachment() != null && this.actionListener != null) {
                this.actionListener.onDownloadAttachment(item);
            }
        });
        fileChipBox.setAlignment(Pos.CENTER_LEFT);
        fileChipBox.getStyleClass().add("attachment-file-chip");
        fileChipBox.getChildren().addAll(fileIcon, fileTextCol, fileDownloadBtn);
        attachmentBox.getChildren().addAll(attachmentImageView, attachmentImageMeta, fileChipBox);

        bubbleLabel.getStyleClass().add("bubble-text");
        bubbleLabel.setWrapText(true);
        bubbleCard.getChildren().addAll(quoteBox, attachmentBox, bubbleLabel);

        timeLabel.getStyleClass().add("message-timestamp");
        tick1.setContent("M 1 5 L 4 8 L 10 2");
        tick1.getStyleClass().add("tick-path");
        tick2.setContent("M 1 5 L 4 8 L 10 2");
        tick2.getStyleClass().add("tick-path");
        ticksBox.setAlignment(Pos.CENTER_LEFT);
        ticksBox.getStyleClass().add("receipt-ticks");
        ticksBox.getChildren().addAll(tick1, tick2);
        Tooltip.install(ticksBox, ticksTooltip);

        editedLabel.getStyleClass().add("message-edited");
        metaRow.setAlignment(Pos.CENTER_LEFT);
        metaRow.getChildren().addAll(timeLabel, ticksBox, editedLabel);

        reactTriggerBtn.getStyleClass().add("react-trigger-btn");
        reactTriggerBtn.setVisible(false);
        reactTriggerBtn.setManaged(false);
        reactTriggerBtn.setOnAction(e -> {
            ChatMessage item = getItem();
            if (item != null && !item.deleted() && item.messageId() > 0 && this.actionListener != null) {
                showReactionPicker(item);
            }
        });

        bubbleAndTriggerRow.setAlignment(Pos.CENTER_LEFT);
        bubbleAndTriggerRow.getChildren().addAll(bubbleCard, reactTriggerBtn);

        reactionsPane.getStyleClass().add("reactions-row");
        reactionsPane.setMaxWidth(360);

        messageRow.setOnMouseEntered(e -> {
            ChatMessage item = getItem();
            boolean canReact = item != null && !item.daySeparator() && !item.deleted() && item.messageId() > 0 && this.actionListener != null;
            reactTriggerBtn.setVisible(canReact);
            reactTriggerBtn.setManaged(canReact);
        });
        messageRow.setOnMouseExited(e -> {
            reactTriggerBtn.setVisible(false);
            reactTriggerBtn.setManaged(false);
        });

        bubbleColumn.getChildren().addAll(senderLabel, bubbleAndTriggerRow, reactionsPane, metaRow);
        messageRow.getChildren().add(bubbleColumn);

        getStyleClass().add("message-cell");
    }

    @Override
    protected void updateItem(ChatMessage item, boolean empty) {
        super.updateItem(item, empty);
        if (empty || item == null) {
            setGraphic(null);
            setText(null);
            setContextMenu(null);
            return;
        }

        if (item.daySeparator()) {
            separatorPill.setText(item.text());
            setGraphic(separatorRow);
            setText(null);
            setContextMenu(null);
            return;
        }

        if (getListView() != null && !bubbleCard.maxWidthProperty().isBound()) {
            bubbleCard.maxWidthProperty().bind(
                    Bindings.max(240, getListView().widthProperty().multiply(0.62))
            );
        }

        boolean showSender = item.showSender();
        senderLabel.setVisible(showSender);
        senderLabel.setManaged(showSender);
        if (showSender) {
            senderLabel.setText(item.sender());
        }

        ChatMessage.ReplyQuote quote = item.replyTo();
        boolean hasQuote = quote != null;
        quoteBox.setVisible(hasQuote);
        quoteBox.setManaged(hasQuote);
        quotePreviewLabel.getStyleClass().setAll("label", "reply-quote-preview");
        if (hasQuote) {
            quoteAuthorLabel.setText(quote.from() != null ? quote.from() : "");
            if (quote.deleted()) {
                quotePreviewLabel.setText("Original message deleted");
                quotePreviewLabel.getStyleClass().add("reply-quote-deleted");
            } else {
                quotePreviewLabel.setText(quote.preview() != null ? quote.preview() : "");
            }
        } else {
            quoteAuthorLabel.setText("");
            quotePreviewLabel.setText("");
        }

        AttachmentItem att = item.deleted() ? null : item.attachment();
        boolean hasAtt = att != null;
        attachmentBox.setVisible(hasAtt);
        attachmentBox.setManaged(hasAtt);
        attachmentImageView.setImage(null);
        if (hasAtt && item.isImageAttachment()) {
            attachmentImageView.setVisible(true);
            attachmentImageView.setManaged(true);
            attachmentImageMeta.setText(att.name() + " (" + FileTransferService.formatSize(att.size()) + ")");
            attachmentImageMeta.setVisible(true);
            attachmentImageMeta.setManaged(true);
            fileChipBox.setVisible(false);
            fileChipBox.setManaged(false);
            if (thumbLoader != null && att.hasThumb()) {
                thumbLoader.apply(att.id()).thenAccept(img -> Platform.runLater(() -> {
                    if (getItem() == item && img != null && !img.isError()) {
                        attachmentImageView.setImage(img);
                    }
                }));
            }
        } else if (hasAtt) {
            attachmentImageView.setVisible(false);
            attachmentImageView.setManaged(false);
            attachmentImageMeta.setVisible(false);
            attachmentImageMeta.setManaged(false);
            fileChipName.setText(att.name());
            fileChipSize.setText(FileTransferService.formatSize(att.size()));
            fileChipBox.setVisible(true);
            fileChipBox.setManaged(true);
        } else {
            attachmentImageView.setVisible(false);
            attachmentImageView.setManaged(false);
            attachmentImageMeta.setVisible(false);
            attachmentImageMeta.setManaged(false);
            fileChipBox.setVisible(false);
            fileChipBox.setManaged(false);
        }

        bubbleLabel.getStyleClass().setAll("label", "bubble-text");
        if (item.deleted()) {
            bubbleLabel.setText("This message was deleted");
            bubbleLabel.getStyleClass().add("message-deleted");
            bubbleLabel.setVisible(true);
            bubbleLabel.setManaged(true);
        } else {
            String txt = item.text() != null ? item.text() : "";
            bubbleLabel.setText(txt);
            boolean showText = !txt.isEmpty() || !hasAtt;
            bubbleLabel.setVisible(showText);
            bubbleLabel.setManaged(showText);
        }

        timeLabel.setText(TimeFormat.formatMessageTime(item.timestamp()));
        boolean showEdited = !item.deleted() && item.edited();
        editedLabel.setVisible(showEdited);
        editedLabel.setManaged(showEdited);

        boolean showTicks = !item.incoming() && !item.deleted();
        ticksBox.setVisible(showTicks);
        ticksBox.setManaged(showTicks);
        ticksBox.getStyleClass().removeAll("tick-grey", "tick-read");
        if (showTicks) {
            ChatMessage.ReceiptStatus status = item.receiptStatus() != null
                    ? item.receiptStatus() : ChatMessage.ReceiptStatus.SENT;
            boolean twoTicks = status != ChatMessage.ReceiptStatus.SENT;
            tick2.setVisible(twoTicks);
            tick2.setManaged(twoTicks);
            ticksBox.getStyleClass().add(status == ChatMessage.ReceiptStatus.READ ? "tick-read" : "tick-grey");
            if (item.memberCount() > 0) {
                ticksTooltip.setText("Read by " + item.readCount() + " of " + item.memberCount());
            } else {
                ticksTooltip.setText(switch (status) {
                    case READ -> "Read";
                    case DELIVERED -> "Delivered";
                    case SENT -> "Sent";
                });
            }
        }

        reactionsPane.getChildren().clear();
        boolean hasReactions = !item.deleted() && item.reactions() != null && !item.reactions().isEmpty();
        reactionsPane.setVisible(hasReactions);
        reactionsPane.setManaged(hasReactions);
        if (hasReactions) {
            for (ChatMessage.ReactionChip chip : item.reactions()) {
                Button chipBtn = new Button();
                chipBtn.getStyleClass().add("reaction-chip");
                if (chip.mine()) {
                    chipBtn.getStyleClass().add("reaction-chip-mine");
                }
                HBox content = new HBox(4);
                content.setAlignment(Pos.CENTER);
                Label countLbl = new Label(String.valueOf(chip.count()));
                countLbl.getStyleClass().add("reaction-chip-count");
                content.getChildren().addAll(EmojiAssets.createIcon(chip.emoji(), 14), countLbl);
                chipBtn.setGraphic(content);
                if (chip.users() != null && !chip.users().isEmpty()) {
                    chipBtn.setTooltip(new Tooltip(String.join(", ", chip.users())));
                }
                chipBtn.setOnAction(e -> {
                    if (actionListener != null) {
                        actionListener.onReact(item, chip.emoji(), !chip.mine());
                    }
                });
                reactionsPane.getChildren().add(chipBtn);
            }
        }

        reactTriggerBtn.setVisible(false);
        reactTriggerBtn.setManaged(false);

        bubbleCard.getStyleClass().removeAll("bubble-incoming", "bubble-outgoing", "bubble-deleted", "bubble-highlighted");
        if (item.incoming()) {
            bubbleCard.getStyleClass().add(item.deleted() ? "bubble-deleted" : "bubble-incoming");
            messageRow.setAlignment(Pos.CENTER_LEFT);
            bubbleColumn.setAlignment(Pos.CENTER_LEFT);
            bubbleAndTriggerRow.setAlignment(Pos.CENTER_LEFT);
            bubbleAndTriggerRow.getChildren().setAll(bubbleCard, reactTriggerBtn);
            reactionsPane.setAlignment(Pos.CENTER_LEFT);
            metaRow.setAlignment(Pos.CENTER_LEFT);
        } else {
            bubbleCard.getStyleClass().add(item.deleted() ? "bubble-deleted" : "bubble-outgoing");
            messageRow.setAlignment(Pos.CENTER_RIGHT);
            bubbleColumn.setAlignment(Pos.CENTER_RIGHT);
            bubbleAndTriggerRow.setAlignment(Pos.CENTER_RIGHT);
            bubbleAndTriggerRow.getChildren().setAll(reactTriggerBtn, bubbleCard);
            reactionsPane.setAlignment(Pos.CENTER_RIGHT);
            metaRow.setAlignment(Pos.CENTER_RIGHT);
        }

        if (item.messageId() > 0 && item.messageId() == highlightedIdSupplier.getAsLong()) {
            bubbleCard.getStyleClass().add("bubble-highlighted");
        }

        setContextMenu(buildContextMenu(item));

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

    private ContextMenu buildContextMenu(ChatMessage item) {
        if (actionListener == null || item.deleted()) {
            return null;
        }
        ContextMenu menu = new ContextMenu();
        menu.getStyleClass().add("message-context-menu");
        MenuItem replyItem = new MenuItem("Reply");
        replyItem.setOnAction(e -> actionListener.onReply(item));
        menu.getItems().add(replyItem);

        if (item.messageId() > 0) {
            Menu reactMenu = new Menu("React");
            for (String emoji : EmojiAssets.ALLOWED_EMOJIS) {
                MenuItem emojiItem = new MenuItem("", EmojiAssets.createIcon(emoji, 16));
                boolean alreadyMine = item.reactions() != null && item.reactions().stream()
                        .anyMatch(r -> r.emoji().equals(emoji) && r.mine());
                emojiItem.setOnAction(e -> actionListener.onReact(item, emoji, !alreadyMine));
                reactMenu.getItems().add(emojiItem);
            }
            menu.getItems().add(reactMenu);
        }

        if (item.messageId() > 0 && isGroupAdminSupplier.getAsBoolean()) {
            boolean pinned = isPinnedPredicate.test(item.messageId());
            MenuItem pinItem = new MenuItem(pinned ? "Unpin" : "Pin");
            pinItem.setOnAction(e -> actionListener.onPin(item, !pinned));
            menu.getItems().add(pinItem);
        }

        if (!item.incoming() && item.messageId() > 0) {
            MenuItem editItem = new MenuItem("Edit");
            editItem.setOnAction(e -> actionListener.onEdit(item));
            MenuItem deleteItem = new MenuItem("Delete");
            deleteItem.getStyleClass().add("menu-item-danger");
            deleteItem.setOnAction(e -> actionListener.onDelete(item));
            menu.getItems().addAll(editItem, deleteItem);
        }
        return menu;
    }

    private void showReactionPicker(ChatMessage item) {
        if (reactTriggerBtn.getScene() == null || reactTriggerBtn.getScene().getWindow() == null) {
            return;
        }
        Popup popup = new Popup();
        popup.setAutoHide(true);
        HBox bar = new HBox(4);
        bar.getStyleClass().add("reaction-picker");
        for (String emoji : EmojiAssets.ALLOWED_EMOJIS) {
            Button btn = new Button();
            btn.getStyleClass().add("reaction-picker-btn");
            btn.setGraphic(EmojiAssets.createIcon(emoji, 18));
            boolean alreadyMine = item.reactions() != null && item.reactions().stream()
                    .anyMatch(r -> r.emoji().equals(emoji) && r.mine());
            btn.setOnAction(e -> {
                popup.hide();
                actionListener.onReact(item, emoji, !alreadyMine);
            });
            bar.getChildren().add(btn);
        }
        bar.getStylesheets().addAll(reactTriggerBtn.getScene().getStylesheets());
        popup.getContent().add(bar);
        Bounds bounds = reactTriggerBtn.localToScreen(reactTriggerBtn.getBoundsInLocal());
        if (bounds != null) {
            popup.show(reactTriggerBtn.getScene().getWindow(), bounds.getMinX(), bounds.getMinY() - 38);
        }
    }
}
