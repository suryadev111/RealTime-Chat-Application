package com.surya.chat.client.ui;

import com.surya.chat.client.model.SessionState;
import com.surya.chat.client.service.AuthService;
import com.surya.chat.client.service.ChatService;
import com.surya.chat.client.util.Prefs;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.File;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Modal settings dialog for server host/port, TLS + trusted certificate, theme, and notification sound.
 */
public final class SettingsDialog {

    private SettingsDialog() {
    }

    public static void show(Window owner, Prefs prefs, Runnable onThemeChanged) {
        show(owner, prefs, onThemeChanged, null, null, null);
    }

    public static void show(Window owner, Prefs prefs, Runnable onThemeChanged, Consumer<Boolean> onSendReadReceiptsChanged) {
        show(owner, prefs, onThemeChanged, onSendReadReceiptsChanged, null, null);
    }

    public static void show(
            Window owner,
            Prefs prefs,
            Runnable onThemeChanged,
            Consumer<Boolean> onSendReadReceiptsChanged,
            ChatService chatService,
            SessionState sessionState) {
        Stage dialog = new Stage();
        dialog.initOwner(owner);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("Settings");
        dialog.setResizable(true);

        Label title = new Label("Settings");
        title.getStyleClass().add("dialog-title");

        Label hostLabel = new Label("Server host (applies on next login)");
        hostLabel.getStyleClass().add("field-label");
        TextField hostField = new TextField(prefs.getHost());
        hostField.getStyleClass().add("auth-input");

        Label portLabel = new Label("Server port");
        portLabel.getStyleClass().add("field-label");
        TextField portField = new TextField(String.valueOf(prefs.getPort()));
        portField.getStyleClass().add("auth-input");

        Label filePortLabel = new Label("File HTTP(S) port");
        filePortLabel.getStyleClass().add("field-label");
        TextField filePortField = new TextField(String.valueOf(prefs.getFilePort()));
        filePortField.getStyleClass().add("auth-input");

        CheckBox tlsCheck = new CheckBox("Use TLS");
        tlsCheck.setSelected(prefs.isTlsEnabled());
        tlsCheck.getStyleClass().add("settings-checkbox");

        Label certLabel = new Label("Trusted certificate (.crt / .pem, optional)");
        certLabel.getStyleClass().add("field-label");
        TextField certField = new TextField(prefs.getTrustedCertPath());
        certField.setPromptText("System default trust store");
        certField.getStyleClass().add("auth-input");
        HBox.setHgrow(certField, Priority.ALWAYS);

        Button browseCertBtn = new Button("Browse...");
        browseCertBtn.getStyleClass().add("secondary-button");
        browseCertBtn.setOnAction(e -> {
            FileChooser chooser = new FileChooser();
            chooser.setTitle("Select Server Certificate");
            chooser.getExtensionFilters().addAll(
                    new FileChooser.ExtensionFilter("Certificates (*.crt, *.pem, *.cer)", "*.crt", "*.pem", "*.cer"),
                    new FileChooser.ExtensionFilter("All Files", "*.*")
            );
            File chosen = chooser.showOpenDialog(dialog);
            if (chosen != null) {
                certField.setText(chosen.getAbsolutePath());
            }
        });

        Button clearCertBtn = new Button("Clear");
        clearCertBtn.getStyleClass().add("secondary-button");
        clearCertBtn.setOnAction(e -> certField.clear());

        HBox certRow = new HBox(6, certField, browseCertBtn, clearCertBtn);

        Label themeLabel = new Label("Theme");
        themeLabel.getStyleClass().add("field-label");
        ComboBox<String> themeBox = new ComboBox<>();
        themeBox.getItems().addAll("dark", "light");
        themeBox.setValue("light".equalsIgnoreCase(prefs.getTheme()) ? "light" : "dark");
        themeBox.setMaxWidth(Double.MAX_VALUE);
        themeBox.getStyleClass().add("settings-combo");

        CheckBox soundCheck = new CheckBox("Play notification sound");
        soundCheck.setSelected(prefs.isSoundEnabled());
        soundCheck.getStyleClass().add("settings-checkbox");

        CheckBox readReceiptsCheck = new CheckBox("Send read receipts");
        readReceiptsCheck.setSelected(prefs.isSendReadReceipts());
        readReceiptsCheck.getStyleClass().add("settings-checkbox");

        CheckBox desktopNotifCheck = new CheckBox("Desktop notifications");
        desktopNotifCheck.setSelected(sessionState != null ? sessionState.isDesktopNotifications() : prefs.isDesktopNotifications());
        desktopNotifCheck.getStyleClass().add("settings-checkbox");

        CheckBox mentionsOnlyCheck = new CheckBox("Notify only for mentions or DMs");
        mentionsOnlyCheck.setSelected(sessionState != null ? sessionState.isNotifyMentionsOrDms() : prefs.isNotifyMentionsOrDms());
        mentionsOnlyCheck.getStyleClass().add("settings-checkbox");

        CheckBox unarchiveOnMsgCheck = new CheckBox("Unarchive chat on new message");
        unarchiveOnMsgCheck.setSelected(sessionState != null ? sessionState.isUnarchiveOnMessage() : prefs.isUnarchiveOnMessage());
        unarchiveOnMsgCheck.getStyleClass().add("settings-checkbox");

        Label statusLabel = new Label();
        statusLabel.setWrapText(true);
        statusLabel.setMinHeight(18);
        statusLabel.getStyleClass().add("inline-error");

        Button testBtn = new Button("Test connection");
        testBtn.getStyleClass().add("secondary-button");
        testBtn.setOnAction(e -> {
            String host = hostField.getText() != null ? hostField.getText().trim() : "";
            if (host.isEmpty()) {
                statusLabel.getStyleClass().remove("status-success");
                if (!statusLabel.getStyleClass().contains("inline-error")) {
                    statusLabel.getStyleClass().add("inline-error");
                }
                statusLabel.setText("Server host cannot be empty");
                return;
            }
            int port;
            try {
                port = Integer.parseInt(portField.getText() != null ? portField.getText().trim() : "");
                if (port < 1 || port > 65535) {
                    statusLabel.setText("Port must be between 1 and 65535");
                    return;
                }
            } catch (NumberFormatException ex) {
                statusLabel.setText("Port must be a valid number");
                return;
            }

            boolean useTls = tlsCheck.isSelected();
            String certPath = certField.getText() != null ? certField.getText().trim() : "";
            testBtn.setDisable(true);
            statusLabel.getStyleClass().remove("status-success");
            statusLabel.setText("Testing connection...");

            Thread worker = new Thread(() -> {
                AuthService.TestResult res = new AuthService().testConnection(host, port, useTls, certPath);
                Platform.runLater(() -> {
                    testBtn.setDisable(false);
                    statusLabel.getStyleClass().removeAll("inline-error", "status-success");
                    statusLabel.getStyleClass().add(res.success() ? "status-success" : "inline-error");
                    statusLabel.setText(res.message());
                });
            }, "chat-test-connection");
            worker.setDaemon(true);
            worker.start();
        });

        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().add("secondary-button");
        cancelBtn.setOnAction(e -> dialog.close());

        Button saveBtn = new Button("Save");
        saveBtn.setDefaultButton(true);
        saveBtn.getStyleClass().add("primary-button");
        HBox.setHgrow(saveBtn, Priority.ALWAYS);
        saveBtn.setMaxWidth(Double.MAX_VALUE);
        saveBtn.setOnAction(e -> {
            String host = hostField.getText() != null ? hostField.getText().trim() : "";
            if (host.isEmpty()) {
                statusLabel.getStyleClass().removeAll("status-success");
                if (!statusLabel.getStyleClass().contains("inline-error")) {
                    statusLabel.getStyleClass().add("inline-error");
                }
                statusLabel.setText("Server host cannot be empty");
                return;
            }
            int port;
            try {
                port = Integer.parseInt(portField.getText() != null ? portField.getText().trim() : "");
                if (port < 1 || port > 65535) {
                    statusLabel.setText("Port must be between 1 and 65535");
                    return;
                }
            } catch (NumberFormatException ex) {
                statusLabel.setText("Port must be a valid number");
                return;
            }

            int filePort;
            try {
                filePort = Integer.parseInt(filePortField.getText() != null ? filePortField.getText().trim() : "");
                if (filePort < 1 || filePort > 65535) {
                    statusLabel.setText("File port must be between 1 and 65535");
                    return;
                }
            } catch (NumberFormatException ex) {
                statusLabel.setText("File port must be a valid number");
                return;
            }

            String prevTheme = prefs.getTheme();
            String newTheme = themeBox.getValue();
            boolean prevReadReceipts = prefs.isSendReadReceipts();
            boolean newReadReceipts = readReceiptsCheck.isSelected();
            prefs.setHost(host);
            prefs.setPort(port);
            prefs.setFilePort(filePort);
            prefs.setTlsEnabled(tlsCheck.isSelected());
            prefs.setTrustedCertPath(certField.getText());
            prefs.setTheme(newTheme);
            prefs.setSoundEnabled(soundCheck.isSelected());
            prefs.setSendReadReceipts(newReadReceipts);
            prefs.setDesktopNotifications(desktopNotifCheck.isSelected());
            prefs.setNotifyMentionsOrDms(mentionsOnlyCheck.isSelected());
            prefs.setUnarchiveOnMessage(unarchiveOnMsgCheck.isSelected());

            if (chatService != null && sessionState != null && sessionState.isConnected()) {
                chatService.setPreferences(
                        soundCheck.isSelected(),
                        desktopNotifCheck.isSelected(),
                        mentionsOnlyCheck.isSelected(),
                        newReadReceipts,
                        unarchiveOnMsgCheck.isSelected());
            }
            if (prevReadReceipts != newReadReceipts && onSendReadReceiptsChanged != null) {
                onSendReadReceiptsChanged.accept(newReadReceipts);
            }
            if (!Objects.equals(prevTheme, newTheme) && onThemeChanged != null) {
                onThemeChanged.run();
            }
            dialog.close();
        });

        HBox buttons = new HBox(10, testBtn, cancelBtn, saveBtn);
        VBox root = new VBox(
                10,
                title,
                hostLabel, hostField,
                portLabel, portField,
                filePortLabel, filePortField,
                tlsCheck,
                certLabel, certRow,
                themeLabel, themeBox,
                soundCheck,
                desktopNotifCheck,
                mentionsOnlyCheck,
                unarchiveOnMsgCheck,
                readReceiptsCheck
        );

        if (chatService != null && sessionState != null && sessionState.isConnected()) {
            // Profile section
            Label profileHeader = new Label("Profile");
            profileHeader.getStyleClass().add("section-header");
            TextField displayNameField = new TextField(sessionState.getDisplayName());
            displayNameField.setPromptText("Display name");
            displayNameField.getStyleClass().add("auth-input");
            TextField bioField = new TextField(sessionState.getBio());
            bioField.setPromptText("Bio");
            bioField.getStyleClass().add("auth-input");
            Button saveProfileBtn = new Button("Save profile");
            saveProfileBtn.getStyleClass().add("secondary-button");
            saveProfileBtn.setOnAction(ev -> {
                saveProfileBtn.setDisable(true);
                chatService.updateProfile(displayNameField.getText(), bioField.getText(), null)
                        .thenAccept(res -> Platform.runLater(() -> {
                            saveProfileBtn.setDisable(false);
                            statusLabel.setText(res.message());
                        }));
            });
            chatService.getProfile(sessionState.getCurrentUsername()).thenAccept(r -> {
                if (r != null && r.ok() && r.raw() != null) {
                    String dn = (r.raw().has("displayName") && !r.raw().get("displayName").isNull())
                            ? r.raw().get("displayName").asText() : "";
                    String b = (r.raw().has("bio") && !r.raw().get("bio").isNull())
                            ? r.raw().get("bio").asText() : "";
                    Platform.runLater(() -> {
                        sessionState.setDisplayName(dn);
                        sessionState.setBio(b);
                        displayNameField.setText(dn);
                        bioField.setText(b);
                    });
                }
            });

            // Change password & sessions section
            Label securityHeader = new Label("Security & Sessions");
            securityHeader.getStyleClass().add("section-header");
            PasswordField oldPwField = new PasswordField();
            oldPwField.setPromptText("Current password");
            oldPwField.getStyleClass().add("auth-input");
            PasswordField newPwField = new PasswordField();
            newPwField.setPromptText("New password (min 6 chars)");
            newPwField.getStyleClass().add("auth-input");
            PasswordField confirmPwField = new PasswordField();
            confirmPwField.setPromptText("Confirm new password");
            confirmPwField.getStyleClass().add("auth-input");
            Button changePwBtn = new Button("Change password");
            changePwBtn.getStyleClass().add("secondary-button");
            changePwBtn.setOnAction(ev -> {
                String oldPw = oldPwField.getText() != null ? oldPwField.getText() : "";
                String newPw = newPwField.getText() != null ? newPwField.getText() : "";
                String confPw = confirmPwField.getText() != null ? confirmPwField.getText() : "";
                if (oldPw.isEmpty() || newPw.length() < 6) {
                    statusLabel.setText("New password must be at least 6 characters.");
                    return;
                }
                if (!newPw.equals(confPw)) {
                    statusLabel.setText("New passwords do not match.");
                    return;
                }
                changePwBtn.setDisable(true);
                chatService.changePassword(oldPw, newPw).thenAccept(res -> Platform.runLater(() -> {
                    changePwBtn.setDisable(false);
                    statusLabel.setText(res.message());
                    if (res.success()) {
                        oldPwField.clear();
                        newPwField.clear();
                        confirmPwField.clear();
                    }
                }));
            });

            Button logoutOthersBtn = new Button("Log out other sessions");
            logoutOthersBtn.getStyleClass().add("secondary-button");
            logoutOthersBtn.setOnAction(ev -> {
                logoutOthersBtn.setDisable(true);
                chatService.logoutOtherSessions().thenAccept(res -> Platform.runLater(() -> {
                    logoutOthersBtn.setDisable(false);
                    statusLabel.setText(res.message());
                }));
            });
            HBox securityBtns = new HBox(8, changePwBtn, logoutOthersBtn);

            // Blocked users section
            Label blockedHeader = new Label("Blocked users");
            blockedHeader.getStyleClass().add("section-header");
            var blockedItems = FXCollections.observableArrayList(sessionState.getBlockedUsers());
            ListView<String> blockedListView = new ListView<>(blockedItems);
            blockedListView.getStyleClass().add("sidebar-list");
            blockedListView.setPrefHeight(90);
            blockedListView.setMaxHeight(120);
            Button unblockBtn = new Button("Unblock selected");
            unblockBtn.getStyleClass().add("secondary-button");
            unblockBtn.setOnAction(ev -> {
                String sel = blockedListView.getSelectionModel().getSelectedItem();
                if (sel != null) {
                    chatService.unblockUser(sel).thenAccept(res -> Platform.runLater(() -> {
                        blockedItems.setAll(sessionState.getBlockedUsers());
                        statusLabel.setText(res.message());
                    }));
                }
            });
            chatService.requestBlockedUsers().thenAccept(list -> Platform.runLater(() -> blockedItems.setAll(list)));

            root.getChildren().addAll(
                    new Separator(), profileHeader, displayNameField, bioField, saveProfileBtn,
                    new Separator(), securityHeader, oldPwField, newPwField, confirmPwField, securityBtns,
                    new Separator(), blockedHeader, blockedListView, unblockBtn
            );
        }

        root.getChildren().addAll(statusLabel, buttons);
        root.setPadding(new Insets(24));
        root.setPrefWidth(440);
        root.getStyleClass().add("dialog-root");

        ScrollPane scroll = new ScrollPane(root);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportHeight(560);
        scroll.getStyleClass().add("dialog-root");

        Scene scene = new Scene(scroll);
        String themeCss = "light".equalsIgnoreCase(prefs.getTheme())
                ? "/com/surya/chat/client/css/theme-light.css"
                : "/com/surya/chat/client/css/theme-dark.css";
        scene.getStylesheets().addAll(
                Objects.requireNonNull(SettingsDialog.class.getResource(themeCss)).toExternalForm(),
                Objects.requireNonNull(SettingsDialog.class.getResource("/com/surya/chat/client/css/components.css")).toExternalForm()
        );
        dialog.setScene(scene);
        dialog.show();
    }
}
