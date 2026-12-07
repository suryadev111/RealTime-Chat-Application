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
    private volatile String currentPassword = "";
    private volatile String serverHost = "localhost";
    private volatile int serverPort = 9090;
    private final BooleanProperty connected = new SimpleBooleanProperty(false);
    private final ObjectProperty<Conversation> selectedConversation = new SimpleObjectProperty<>();
    private final ObservableList<Conversation> directConversations = FXCollections.observableArrayList();
    private final ObservableList<Conversation> groupConversations = FXCollections.observableArrayList();
    private final ObservableSet<String> onlineUsers = FXCollections.observableSet();

    public String getCurrentUsername() {
        return currentUsername.get();
    }

    public void setCurrentUsername(String username) {
        this.currentUsername.set(username);
    }

    public StringProperty currentUsernameProperty() {
        return currentUsername;
    }

    public String getCurrentPassword() {
        return currentPassword;
    }

    public void setCurrentPassword(String password) {
        this.currentPassword = password != null ? password : "";
    }

    public void clearCredentials() {
        this.currentPassword = "";
        this.currentUsername.set("");
    }

    public String getServerHost() {
        return serverHost;
    }

    public int getServerPort() {
        return serverPort;
    }

    public void setServerEndpoint(String host, int port) {
        this.serverHost = host;
        this.serverPort = port;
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
}
