package com.surya.chat.client.ui;

import com.surya.chat.client.util.Prefs;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.Objects;

/**
 * Modal settings dialog for server host/port (saved to Prefs), theme, and notification sound.
 */
public final class SettingsDialog {

    private SettingsDialog() {
    }

    public static void show(Window owner, Prefs prefs, Runnable onThemeChanged) {
        Stage dialog = new Stage();
        dialog.initOwner(owner);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("Settings");
        dialog.setResizable(false);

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

        Label errorLabel = new Label();
        errorLabel.setMinHeight(18);
        errorLabel.getStyleClass().add("inline-error");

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
                errorLabel.setText("Server host cannot be empty");
                return;
            }
            int port;
            try {
                port = Integer.parseInt(portField.getText() != null ? portField.getText().trim() : "");
                if (port < 1 || port > 65535) {
                    errorLabel.setText("Port must be between 1 and 65535");
                    return;
                }
            } catch (NumberFormatException ex) {
                errorLabel.setText("Port must be a valid number");
                return;
            }

            String prevTheme = prefs.getTheme();
            String newTheme = themeBox.getValue();
            prefs.setHost(host);
            prefs.setPort(port);
            prefs.setTheme(newTheme);
            prefs.setSoundEnabled(soundCheck.isSelected());

            if (!Objects.equals(prevTheme, newTheme) && onThemeChanged != null) {
                onThemeChanged.run();
            }
            dialog.close();
        });

        HBox buttons = new HBox(10, cancelBtn, saveBtn);
        VBox root = new VBox(
                10,
                title,
                hostLabel, hostField,
                portLabel, portField,
                themeLabel, themeBox,
                soundCheck,
                errorLabel,
                buttons
        );
        root.setPadding(new Insets(24));
        root.setPrefWidth(380);
        root.getStyleClass().add("dialog-root");

        Scene scene = new Scene(root);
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
