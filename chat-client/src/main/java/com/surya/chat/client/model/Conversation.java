package com.surya.chat.client.model;

import com.surya.chat.client.util.TimeFormat;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;

import java.time.Instant;

/**
 * Observable conversation model (1-on-1 DM or group) bound to the sidebar and message pane.
 */
public class Conversation {

    public enum Type {
        DIRECT,
        GROUP
    }

    private final String id;
    private final Type type;
    private final ObservableList<ChatMessage> messages = FXCollections.observableArrayList();
    private final IntegerProperty unreadCount = new SimpleIntegerProperty(0);
    private final BooleanProperty online = new SimpleBooleanProperty(false);
    private final StringProperty lastMessagePreview = new SimpleStringProperty("");
    private final StringProperty lastMessageTime = new SimpleStringProperty("");
    private Instant lastMessageInstant;
    private boolean historyLoaded;

    public Conversation(String id, Type type, boolean online, int unreadCount) {
        this.id = id;
        this.type = type;
        this.online.set(online);
        this.unreadCount.set(unreadCount);

        this.messages.addListener((ListChangeListener<ChatMessage>) change -> updateLastMessageMetadata());
    }

    private void updateLastMessageMetadata() {
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatMessage msg = messages.get(i);
            if (!msg.daySeparator()) {
                String preview;
                if (!msg.incoming()) {
                    preview = "You: " + msg.text();
                } else if (type == Type.GROUP) {
                    preview = msg.sender() + ": " + msg.text();
                } else {
                    preview = msg.text();
                }
                lastMessagePreview.set(preview.replace('\n', ' '));
                lastMessageTime.set(TimeFormat.formatMessageTime(msg.timestamp()));
                lastMessageInstant = msg.timestamp();
                return;
            }
        }
        lastMessagePreview.set("");
        lastMessageTime.set("");
        lastMessageInstant = null;
    }

    public String getId() {
        return id;
    }

    public Type getType() {
        return type;
    }

    public ObservableList<ChatMessage> getMessages() {
        return messages;
    }

    public int getUnreadCount() {
        return unreadCount.get();
    }

    public void setUnreadCount(int count) {
        this.unreadCount.set(Math.max(0, count));
    }

    public IntegerProperty unreadCountProperty() {
        return unreadCount;
    }

    public boolean isOnline() {
        return online.get();
    }

    public void setOnline(boolean value) {
        this.online.set(value);
    }

    public BooleanProperty onlineProperty() {
        return online;
    }

    public String getLastMessagePreview() {
        return lastMessagePreview.get();
    }

    public StringProperty lastMessagePreviewProperty() {
        return lastMessagePreview;
    }

    public String getLastMessageTime() {
        return lastMessageTime.get();
    }

    public StringProperty lastMessageTimeProperty() {
        return lastMessageTime;
    }

    public Instant getLastMessageInstant() {
        return lastMessageInstant;
    }

    public boolean isHistoryLoaded() {
        return historyLoaded;
    }

    public void setHistoryLoaded(boolean historyLoaded) {
        this.historyLoaded = historyLoaded;
    }
}
