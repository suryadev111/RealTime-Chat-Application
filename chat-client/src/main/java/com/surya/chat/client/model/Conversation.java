package com.surya.chat.client.model;

import com.surya.chat.client.net.ServerMessage.GroupMemberItem;
import com.surya.chat.client.net.ServerMessage.GroupPinItem;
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

    private volatile String id;
    private volatile int groupId;
    private final Type type;
    private final StringProperty displayName = new SimpleStringProperty("");
    private final StringProperty role = new SimpleStringProperty("MEMBER");
    private final StringProperty description = new SimpleStringProperty("");
    private final BooleanProperty muted = new SimpleBooleanProperty(false);
    private final BooleanProperty archived = new SimpleBooleanProperty(false);
    private final StringProperty lastSeenText = new SimpleStringProperty("");
    private final StringProperty inviteCode = new SimpleStringProperty("");
    private final ObservableList<GroupMemberItem> members = FXCollections.observableArrayList();
    private final ObservableList<GroupPinItem> pins = FXCollections.observableArrayList();
    private final ObservableList<ChatMessage> messages = FXCollections.observableArrayList();
    private final IntegerProperty unreadCount = new SimpleIntegerProperty(0);
    private final BooleanProperty online = new SimpleBooleanProperty(false);
    private final StringProperty lastMessagePreview = new SimpleStringProperty("");
    private final StringProperty lastMessageTime = new SimpleStringProperty("");
    private final StringProperty historyError = new SimpleStringProperty("");
    private final StringProperty typingText = new SimpleStringProperty("");
    private final java.util.List<String> typingUsers = new java.util.ArrayList<>();
    private Instant lastMessageInstant;
    private boolean historyLoaded;

    public Conversation(String id, Type type, boolean online, int unreadCount) {
        this.id = id;
        this.displayName.set(id);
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
                String bodyText = msg.text();
                if ((bodyText == null || bodyText.isEmpty()) && msg.attachment() != null) {
                    bodyText = "Attachment: " + msg.attachment().name();
                }
                if (msg.deleted()) {
                    preview = "message deleted";
                } else if (!msg.incoming()) {
                    preview = "You: " + bodyText;
                } else if (type == Type.GROUP) {
                    preview = msg.sender() + ": " + bodyText;
                } else {
                    preview = bodyText;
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

    public String getHistoryError() {
        return historyError.get();
    }

    public void setHistoryError(String error) {
        this.historyError.set(error != null ? error : "");
    }

    public StringProperty historyErrorProperty() {
        return historyError;
    }

    public boolean isArchived() {
        return archived.get();
    }

    public void setArchived(boolean value) {
        this.archived.set(value);
    }

    public BooleanProperty archivedProperty() {
        return archived;
    }

    public String getLastSeenText() {
        return lastSeenText.get();
    }

    public void setLastSeenText(String text) {
        this.lastSeenText.set(text != null ? text : "");
    }

    public StringProperty lastSeenTextProperty() {
        return lastSeenText;
    }

    public String getTypingText() {
        return typingText.get();
    }

    public StringProperty typingTextProperty() {
        return typingText;
    }

    public void setUserTyping(String username, boolean typing) {
        if (username == null || username.isBlank()) {
            return;
        }
        if (typing) {
            if (!typingUsers.contains(username)) {
                typingUsers.add(username);
            }
        } else {
            typingUsers.remove(username);
        }
        updateTypingText();
    }

    public void clearTyping() {
        typingUsers.clear();
        typingText.set("");
    }

    public StringProperty displayNameProperty() {
        return displayName;
    }

    public void renameGroup(String newName) {
        if (newName != null && !newName.isBlank()) {
            this.id = newName;
            this.displayName.set(newName);
        }
    }

    public int getGroupId() {
        return groupId;
    }

    public void setGroupId(int groupId) {
        this.groupId = groupId;
    }

    public String getRole() {
        return role.get();
    }

    public void setRole(String role) {
        this.role.set(role != null ? role : "MEMBER");
    }

    public StringProperty roleProperty() {
        return role;
    }

    public boolean isAdmin() {
        return "ADMIN".equals(role.get());
    }

    public String getDescription() {
        return description.get();
    }

    public void setDescription(String description) {
        this.description.set(description != null ? description : "");
    }

    public StringProperty descriptionProperty() {
        return description;
    }

    public boolean isMuted() {
        return muted.get();
    }

    public void setMuted(boolean muted) {
        this.muted.set(muted);
    }

    public BooleanProperty mutedProperty() {
        return muted;
    }

    public String getInviteCode() {
        return inviteCode.get();
    }

    public void setInviteCode(String inviteCode) {
        this.inviteCode.set(inviteCode != null ? inviteCode : "");
    }

    public StringProperty inviteCodeProperty() {
        return inviteCode;
    }

    public ObservableList<GroupMemberItem> getMembers() {
        return members;
    }

    public ObservableList<GroupPinItem> getPins() {
        return pins;
    }

    private void updateTypingText() {
        if (typingUsers.isEmpty()) {
            typingText.set("");
        } else if (typingUsers.size() == 1) {
            typingText.set(typingUsers.get(0) + " is typing...");
        } else if (typingUsers.size() == 2) {
            typingText.set(typingUsers.get(0) + " and " + typingUsers.get(1) + " are typing...");
        } else {
            typingText.set(typingUsers.size() + " people are typing...");
        }
    }
}
