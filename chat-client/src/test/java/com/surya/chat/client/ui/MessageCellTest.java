package com.surya.chat.client.ui;

import com.surya.chat.client.model.ChatMessage;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.paint.Paint;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessageCellTest {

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
    void rendersReplyQuoteEditedTagAndDeletedPlaceholder() throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                MessageCell cell = new MessageCell();

                // 1. Reply + edited message
                ChatMessage replyEdited = ChatMessage.of(
                        10L, "alice", "Updated reply",
                        Instant.now(), false,
                        true, false,
                        new ChatMessage.ReplyQuote(9L, "bob", "Original text", false));
                cell.updateItem(replyEdited, false);
                List<String> texts1 = collectLabelTexts(cell.getGraphic());
                assertTrue(texts1.contains("bob"), "Should show quoted sender");
                assertTrue(texts1.contains("Original text"), "Should show quoted preview");
                assertTrue(texts1.contains("Updated reply"), "Should show edited body");
                assertTrue(texts1.contains("edited"), "Should show edited tag");

                // 2. Deleted reply target + deleted message
                ChatMessage deletedMsg = ChatMessage.of(
                        11L, "alice", "",
                        Instant.now(), false,
                        false, true,
                        new ChatMessage.ReplyQuote(8L, "bob", "", true));
                cell.updateItem(deletedMsg, false);
                List<String> texts2 = collectLabelTexts(cell.getGraphic());
                assertTrue(texts2.contains("Original message deleted"), "Should show deleted quote placeholder");
                assertTrue(texts2.contains("This message was deleted"), "Should show deleted message placeholder");

                // 3. Cell reuse back to normal incoming message clears deleted state
                ChatMessage normalIncoming = ChatMessage.of(
                        12L, "bob", "Back to normal",
                        Instant.now(), true,
                        false, false, null);
                cell.updateItem(normalIncoming, false);
                List<String> texts3 = collectLabelTexts(cell.getGraphic());
                assertTrue(texts3.contains("Back to normal"));
                assertTrue(!texts3.contains("This message was deleted"));

                done.complete(null);
            } catch (Throwable t) {
                done.completeExceptionally(t);
            }
        });
        done.get(5, TimeUnit.SECONDS);
    }

    @Test
    void incomingAndOutgoingBubblesHaveAccessibleContrastAndThemedContextMenuInBothThemes() throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                MessageCell.ActionListener noop = new MessageCell.ActionListener() {
                    @Override public void onReply(ChatMessage m) {}
                    @Override public void onEdit(ChatMessage m) {}
                    @Override public void onDelete(ChatMessage m) {}
                    @Override public void onJumpToMessage(long id) {}
                };

                for (String theme : List.of("theme-dark.css", "theme-light.css")) {
                    MessageCell incomingCell = new MessageCell(noop, () -> -1L);
                    MessageCell outgoingCell = new MessageCell(noop, () -> -1L);
                    VBox container = new VBox(incomingCell, outgoingCell);
                    Scene scene = new Scene(container, 600, 300);
                    scene.getStylesheets().addAll(
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/" + theme)).toExternalForm(),
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/components.css")).toExternalForm()
                    );

                    incomingCell.updateItem(ChatMessage.of(1L, "soma", "what u doing?", Instant.now(), true, false, false, null), false);
                    outgoingCell.updateItem(ChatMessage.of(2L, "surya", "hiii", Instant.now(), false, false, false, null), false);
                    container.applyCss();
                    container.layout();

                    assertBubbleContrast(incomingCell, theme, "incoming");
                    assertBubbleContrast(outgoingCell, theme, "outgoing");

                    ContextMenu outMenu = outgoingCell.getContextMenu();
                    assertNotNull(outMenu);
                    assertTrue(outMenu.getStyleClass().contains("message-context-menu"), "ContextMenu should be themed in " + theme);
                    MenuItem deleteItem = outMenu.getItems().stream()
                            .filter(mi -> "Delete".equals(mi.getText()))
                            .findFirst().orElse(null);
                    assertNotNull(deleteItem);
                    assertTrue(deleteItem.getStyleClass().contains("menu-item-danger"));

                    // Deleted outgoing message uses muted .bubble-deleted surface (no accent), dimmed italic text, no edited/context menu
                    outgoingCell.updateItem(ChatMessage.of(3L, "surya", "", Instant.now(), false, true, true, null), false);
                    container.applyCss();
                    container.layout();
                    VBox deletedCard = (VBox) outgoingCell.getGraphic().lookup(".bubble-deleted");
                    assertNotNull(deletedCard, "Deleted outgoing message should use .bubble-deleted in " + theme);
                    assertTrue(!deletedCard.getStyleClass().contains("bubble-outgoing"));
                    Label deletedLabel = (Label) deletedCard.lookup(".bubble-text");
                    assertEquals("This message was deleted", deletedLabel.getText());
                    assertTrue(deletedLabel.getOpacity() < 1.0);
                    assertTrue(outgoingCell.getContextMenu() == null, "Deleted message should have no context menu");
                    Node ticksOnDeleted = outgoingCell.getGraphic().lookup(".receipt-ticks");
                    assertTrue(ticksOnDeleted == null || !ticksOnDeleted.isVisible(), "Deleted message should hide ticks");
                    Node rxOnDeleted = outgoingCell.getGraphic().lookup(".reactions-row");
                    assertTrue(rxOnDeleted == null || !rxOnDeleted.isVisible(), "Deleted message should hide reactions");

                    // Receipt ticks (SENT -> DELIVERED -> READ) & group weakest state + reaction chips
                    ChatMessage sentMsg = ChatMessage.of(4L, "surya", "hi", Instant.now(), false, false, false, null)
                            .withReactions(List.of(new ChatMessage.ReactionChip("👍", 2, true, List.of("surya", "bob"))));
                    outgoingCell.updateItem(sentMsg, false);
                    Node ticks = outgoingCell.getGraphic().lookup(".receipt-ticks");
                    assertNotNull(ticks);
                    assertTrue(ticks.isVisible());
                    assertTrue(ticks.getStyleClass().contains("tick-grey"));
                    assertEquals(1, ((javafx.scene.layout.HBox) ticks).getChildren().stream().filter(Node::isVisible).count());

                    ChatMessage delivMsg = sentMsg.withReceiptStatus(ChatMessage.ReceiptStatus.DELIVERED);
                    outgoingCell.updateItem(delivMsg, false);
                    assertEquals(2, ((javafx.scene.layout.HBox) ticks).getChildren().stream().filter(Node::isVisible).count());
                    assertTrue(ticks.getStyleClass().contains("tick-grey"));

                    ChatMessage readMsg = delivMsg.withReceiptStatus(ChatMessage.ReceiptStatus.READ);
                    outgoingCell.updateItem(readMsg, false);
                    assertTrue(ticks.getStyleClass().contains("tick-read"));

                    // Group aggregation: readCount < memberCount -> not READ yet
                    ChatMessage grpPartial = ChatMessage.groupOf(5L, "surya", "team", Instant.now(), false, false, false, null)
                            .withGroupReceipts(4, 2, 4);
                    outgoingCell.updateItem(grpPartial, false);
                    assertTrue(ticks.getStyleClass().contains("tick-grey"), "Group should only be READ when all members read");

                    // Reaction chip mine styling
                    Node chip = outgoingCell.getGraphic().lookup(".reaction-chip");
                    // Re-check on sentMsg which had reactions
                    outgoingCell.updateItem(sentMsg, false);
                    chip = outgoingCell.getGraphic().lookup(".reaction-chip");
                    assertNotNull(chip);
                    assertTrue(chip.getStyleClass().contains("reaction-chip-mine"));
                }

                done.complete(null);
            } catch (Throwable t) {
                done.completeExceptionally(t);
            }
        });
        done.get(5, TimeUnit.SECONDS);
    }

    private static void assertBubbleContrast(MessageCell cell, String theme, String kind) {
        VBox bubbleCard = (VBox) cell.getGraphic().lookup(kind.equals("incoming") ? ".bubble-incoming" : ".bubble-outgoing");
        assertNotNull(bubbleCard, "Missing bubbleCard for " + kind + " in " + theme);
        Label bubbleText = (Label) bubbleCard.lookup(".bubble-text");
        assertNotNull(bubbleText, "Missing .bubble-text for " + kind + " in " + theme);
        assertEquals(1.0, bubbleText.getOpacity(), 0.01);

        Paint bgPaint = bubbleCard.getBackground().getFills().get(0).getFill();
        Paint fgPaint = bubbleText.getTextFill();
        assertTrue(bgPaint instanceof Color && fgPaint instanceof Color, "Expected solid Color paints for " + kind);
        double ratio = contrastRatio((Color) fgPaint, (Color) bgPaint);
        assertTrue(ratio >= 4.5,
                "Insufficient contrast (" + String.format("%.2f", ratio) + ") for " + kind + " bubble in " + theme
                        + " (fg=" + fgPaint + ", bg=" + bgPaint + ")");
    }

    private static double contrastRatio(Color a, Color b) {
        double l1 = relativeLuminance(a);
        double l2 = relativeLuminance(b);
        double lighter = Math.max(l1, l2);
        double darker = Math.min(l1, l2);
        return (lighter + 0.05) / (darker + 0.05);
    }

    private static double relativeLuminance(Color c) {
        return 0.2126 * linearize(c.getRed())
                + 0.7152 * linearize(c.getGreen())
                + 0.0722 * linearize(c.getBlue());
    }

    private static double linearize(double channel) {
        return channel <= 0.03928 ? channel / 12.92 : Math.pow((channel + 0.055) / 1.055, 2.4);
    }

    private static List<String> collectLabelTexts(Node node) {
        List<String> out = new ArrayList<>();
        if (node instanceof Label l && l.isVisible()) {
            out.add(l.getText());
        }
        if (node instanceof javafx.scene.Parent p) {
            for (Node child : p.getChildrenUnmodifiable()) {
                out.addAll(collectLabelTexts(child));
            }
        }
        return out;
    }
}
