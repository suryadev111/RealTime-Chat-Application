package com.surya.chat.client.model;

import com.surya.chat.client.net.ServerMessage.AttachmentItem;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Immutable chat message item rendered inside a {@link Conversation}.
 */
public record ChatMessage(
        long messageId,
        String sender,
        String text,
        Instant timestamp,
        boolean incoming,
        boolean daySeparator,
        boolean showSender,
        boolean animate,
        boolean edited,
        boolean deleted,
        ReplyQuote replyTo,
        ReceiptStatus receiptStatus,
        int deliveredCount,
        int readCount,
        int memberCount,
        List<ReactionChip> reactions,
        AttachmentItem attachment
) {
    public enum ReceiptStatus {
        SENT, DELIVERED, READ
    }

    public record ReplyQuote(long messageId, String from, String preview, boolean deleted) {
    }

    public record ReactionChip(String emoji, int count, boolean mine, List<String> users) {
    }

    public ChatMessage(
            long messageId, String sender, String text, Instant timestamp,
            boolean incoming, boolean daySeparator, boolean showSender, boolean animate,
            boolean edited, boolean deleted, ReplyQuote replyTo,
            ReceiptStatus receiptStatus, int deliveredCount, int readCount, int memberCount,
            List<ReactionChip> reactions) {
        this(messageId, sender, text, timestamp, incoming, daySeparator, showSender, animate,
                edited, deleted, replyTo, receiptStatus, deliveredCount, readCount, memberCount, reactions, null);
    }

    public ChatMessage(
            long messageId, String sender, String text, Instant timestamp,
            boolean incoming, boolean daySeparator, boolean showSender, boolean animate,
            boolean edited, boolean deleted, ReplyQuote replyTo) {
        this(messageId, sender, text, timestamp, incoming, daySeparator, showSender, animate,
                edited, deleted, replyTo, ReceiptStatus.SENT, 0, 0, 0, List.of(), null);
    }

    public static ChatMessage of(String sender, String text, Instant timestamp, boolean incoming) {
        return new ChatMessage(0L, sender, text, timestamp, incoming, false, false, true, false, false, null);
    }

    public static ChatMessage of(long messageId, String sender, String text, Instant timestamp,
                                 boolean incoming, boolean edited, boolean deleted, ReplyQuote replyTo) {
        return new ChatMessage(messageId, sender, text, timestamp, incoming, false, false, true, edited, deleted, replyTo);
    }

    public static ChatMessage ofHistory(String sender, String text, Instant timestamp, boolean incoming) {
        return new ChatMessage(0L, sender, text, timestamp, incoming, false, false, false, false, false, null);
    }

    public static ChatMessage ofHistory(long messageId, String sender, String text, Instant timestamp,
                                        boolean incoming, boolean edited, boolean deleted, ReplyQuote replyTo) {
        return new ChatMessage(messageId, sender, text, timestamp, incoming, false, false, false, edited, deleted, replyTo);
    }

    public static ChatMessage groupOf(String sender, String text, Instant timestamp, boolean incoming) {
        return new ChatMessage(0L, sender, text, timestamp, incoming, false, incoming, true, false, false, null);
    }

    public static ChatMessage groupOf(long messageId, String sender, String text, Instant timestamp,
                                      boolean incoming, boolean edited, boolean deleted, ReplyQuote replyTo) {
        return new ChatMessage(messageId, sender, text, timestamp, incoming, false, incoming, true, edited, deleted, replyTo);
    }

    public static ChatMessage groupHistoryOf(String sender, String text, Instant timestamp, boolean incoming) {
        return new ChatMessage(0L, sender, text, timestamp, incoming, false, incoming, false, false, false, null);
    }

    public static ChatMessage groupHistoryOf(long messageId, String sender, String text, Instant timestamp,
                                             boolean incoming, boolean edited, boolean deleted, ReplyQuote replyTo) {
        return new ChatMessage(messageId, sender, text, timestamp, incoming, false, incoming, false, edited, deleted, replyTo);
    }

    public static ChatMessage separator(String label) {
        return new ChatMessage(0L, "", label, Instant.now(), false, true, false, false, false, false, null);
    }

    public ChatMessage withMessageId(long id) {
        return new ChatMessage(id, sender, text, timestamp, incoming, daySeparator, showSender, false,
                edited, deleted, replyTo, receiptStatus, deliveredCount, readCount, memberCount, reactions, attachment);
    }

    public ChatMessage withEdited(String newText) {
        return new ChatMessage(messageId, sender, newText, timestamp, incoming, daySeparator, showSender, false,
                true, deleted, replyTo, receiptStatus, deliveredCount, readCount, memberCount, reactions, attachment);
    }

    public ChatMessage withDeleted() {
        return new ChatMessage(messageId, sender, "", timestamp, incoming, daySeparator, showSender, false,
                edited, true, replyTo, ReceiptStatus.SENT, 0, 0, 0, List.of(), null);
    }

    public ChatMessage withReplyDeleted() {
        if (replyTo == null) {
            return this;
        }
        return new ChatMessage(messageId, sender, text, timestamp, incoming, daySeparator, showSender, false,
                edited, deleted, new ReplyQuote(replyTo.messageId(), replyTo.from(), null, true),
                receiptStatus, deliveredCount, readCount, memberCount, reactions, attachment);
    }

    public ChatMessage withReceiptStatus(ReceiptStatus status) {
        if (status == null || status.ordinal() <= this.receiptStatus.ordinal()) {
            return this;
        }
        return new ChatMessage(messageId, sender, text, timestamp, incoming, daySeparator, showSender, false,
                edited, deleted, replyTo, status, deliveredCount, readCount, memberCount, reactions, attachment);
    }

    public ChatMessage withGroupReceipts(int delivered, int read, int members) {
        ReceiptStatus weakest = ReceiptStatus.SENT;
        if (members > 0 && read >= members) {
            weakest = ReceiptStatus.READ;
        } else if (members > 0 && delivered >= members) {
            weakest = ReceiptStatus.DELIVERED;
        }
        return new ChatMessage(messageId, sender, text, timestamp, incoming, daySeparator, showSender, false,
                edited, deleted, replyTo, weakest, delivered, read, members, reactions, attachment);
    }

    public ChatMessage withReactions(List<ReactionChip> newReactions) {
        return new ChatMessage(messageId, sender, text, timestamp, incoming, daySeparator, showSender, false,
                edited, deleted, replyTo, receiptStatus, deliveredCount, readCount, memberCount,
                newReactions != null ? List.copyOf(newReactions) : List.of(), attachment);
    }

    public ChatMessage withAttachment(AttachmentItem att) {
        return new ChatMessage(messageId, sender, text, timestamp, incoming, daySeparator, showSender, animate,
                edited, deleted, replyTo, receiptStatus, deliveredCount, readCount, memberCount, reactions, att);
    }

    public boolean isImageAttachment() {
        return attachment != null && attachment.mime() != null
                && (attachment.mime().equals("image/jpeg") || attachment.mime().equals("image/png"));
    }

    public ChatMessage withReactionToggled(String emoji, String actor, String currentUsername, boolean on) {
        if (deleted) {
            return this;
        }
        List<ReactionChip> updated = new ArrayList<>(reactions != null ? reactions : List.of());
        boolean isSelf = actor != null && actor.equals(currentUsername);
        int idx = -1;
        for (int i = 0; i < updated.size(); i++) {
            if (updated.get(i).emoji().equals(emoji)) {
                idx = i;
                break;
            }
        }
        if (on) {
            if (idx >= 0) {
                ReactionChip existing = updated.get(idx);
                if (existing.users().contains(actor) || (isSelf && existing.mine())) {
                    return this;
                }
                List<String> users = new ArrayList<>(existing.users());
                if (actor != null && users.size() < 5 && !users.contains(actor)) {
                    users.add(actor);
                }
                updated.set(idx, new ReactionChip(emoji, existing.count() + 1, existing.mine() || isSelf, List.copyOf(users)));
            } else {
                List<String> users = actor != null ? List.of(actor) : List.of();
                updated.add(new ReactionChip(emoji, 1, isSelf, users));
            }
        } else if (idx >= 0) {
            ReactionChip existing = updated.get(idx);
            int nextCount = Math.max(0, existing.count() - 1);
            if (nextCount == 0) {
                updated.remove(idx);
            } else {
                List<String> users = new ArrayList<>(existing.users());
                if (actor != null) {
                    users.remove(actor);
                }
                updated.set(idx, new ReactionChip(emoji, nextCount, !isSelf && existing.mine(), List.copyOf(users)));
            }
        }
        return withReactions(updated);
    }
}
