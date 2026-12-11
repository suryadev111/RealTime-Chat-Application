package com.surya.chat.client.model;

import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.ObservableSet;

/**
 * Observable session state shared across client controllers.
 */
public class SessionState {

    private final StringProperty currentUsername = new SimpleStringProperty("");
    private volatile String sessionToken = "";
    private volatile String serverHost = "localhost";
    private volatile int serverPort = 9090;
    private volatile boolean tlsEnabled = false;
    private volatile String trustedCertPath = "";
    private final BooleanProperty connected = new SimpleBooleanProperty(false);
    private final ObjectProperty<Conversation> selectedConversation = new SimpleObjectProperty<>();
    private final ObservableList<Conversation> directConversations = FXCollections.observableArrayList();
    private final ObservableList<Conversation> groupConversations = FXCollections.observableArrayList();
    private final ObservableSet<String> onlineUsers = FXCollections.observableSet();
    private final ObservableSet<String> blockedUsers = FXCollections.observableSet();
    private final BooleanProperty desktopNotifications = new SimpleBooleanProperty(false);
    private final BooleanProperty notifyMentionsOrDms = new SimpleBooleanProperty(false);
    private final BooleanProperty unarchiveOnMessage = new SimpleBooleanProperty(false);
    private final StringProperty displayName = new SimpleStringProperty("");
    private final StringProperty bio = new SimpleStringProperty("");
    private final StringProperty avatarAttachmentId = new SimpleStringProperty("");

    public String getCurrentUsername() {
        return currentUsername.get();
    }

    public void setCurrentUsername(String username) {
        this.currentUsername.set(username);
    }

    public StringProperty currentUsernameProperty() {
        return currentUsername;
    }

    public String getSessionToken() {
        return sessionToken;
    }

    public void setSessionToken(String token) {
        this.sessionToken = token != null ? token : "";
    }

    public void clearCredentials() {
        this.sessionToken = "";
        this.currentUsername.set("");
        this.displayName.set("");
        this.bio.set("");
        this.avatarAttachmentId.set("");
        this.blockedUsers.clear();
        this.desktopNotifications.set(false);
        this.notifyMentionsOrDms.set(false);
        this.unarchiveOnMessage.set(false);
    }

    public String getServerHost() {
        return serverHost;
    }

    public int getServerPort() {
        return serverPort;
    }

    private int filePort = 9091;

    public int getFilePort() {
        return filePort;
    }

    public void setFilePort(int filePort) {
        this.filePort = filePort;
    }

    public boolean isTlsEnabled() {
        return tlsEnabled;
    }

    public String getTrustedCertPath() {
        return trustedCertPath;
    }

    public void setServerEndpoint(String host, int port) {
        setServerEndpoint(host, port, false, "");
    }

    public void setServerEndpoint(String host, int port, boolean tlsEnabled) {
        setServerEndpoint(host, port, tlsEnabled, "");
    }

    public void setServerEndpoint(String host, int port, boolean tlsEnabled, String trustedCertPath) {
        this.serverHost = host;
        this.serverPort = port;
        this.tlsEnabled = tlsEnabled;
        this.trustedCertPath = trustedCertPath != null ? trustedCertPath : "";
    }

    public boolean isConnected() {
        return connected.get();
    }

    public void setConnected(boolean value) {
        this.connected.set(value);
    }

    public BooleanProperty connectedProperty() {
        return connected;
    }

    public Conversation getSelectedConversation() {
        return selectedConversation.get();
    }

    public void setSelectedConversation(Conversation conversation) {
        this.selectedConversation.set(conversation);
    }

    public ObjectProperty<Conversation> selectedConversationProperty() {
        return selectedConversation;
    }

    public ObservableList<Conversation> getDirectConversations() {
        return directConversations;
    }

    public ObservableList<Conversation> getGroupConversations() {
        return groupConversations;
    }

    public ObservableSet<String> getOnlineUsers() {
        return onlineUsers;
    }

    public ObservableSet<String> getBlockedUsers() {
        return blockedUsers;
    }

    public boolean isDesktopNotifications() { return desktopNotifications.get(); }
    public void setDesktopNotifications(boolean v) { desktopNotifications.set(v); }
    public BooleanProperty desktopNotificationsProperty() { return desktopNotifications; }

    public boolean isNotifyMentionsOrDms() { return notifyMentionsOrDms.get(); }
    public void setNotifyMentionsOrDms(boolean v) { notifyMentionsOrDms.set(v); }
    public BooleanProperty notifyMentionsOrDmsProperty() { return notifyMentionsOrDms; }

    public boolean isUnarchiveOnMessage() { return unarchiveOnMessage.get(); }
    public void setUnarchiveOnMessage(boolean v) { unarchiveOnMessage.set(v); }
    public BooleanProperty unarchiveOnMessageProperty() { return unarchiveOnMessage; }

    public String getDisplayName() { return displayName.get(); }
    public void setDisplayName(String v) { displayName.set(v != null ? v : ""); }
    public StringProperty displayNameProperty() { return displayName; }

    public String getBio() { return bio.get(); }
    public void setBio(String v) { bio.set(v != null ? v : ""); }
    public StringProperty bioProperty() { return bio; }

    public String getAvatarAttachmentId() { return avatarAttachmentId.get(); }
    public void setAvatarAttachmentId(String v) { avatarAttachmentId.set(v != null ? v : ""); }
    public StringProperty avatarAttachmentIdProperty() { return avatarAttachmentId; }
}
