package com.surya.chat.client.ui;

import com.surya.chat.client.service.ChatService.ActionResult;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * Modal dialog for creating or joining a chat group with inline server error feedback.
 */
public final class NewGroupDialog {

    private NewGroupDialog() {
    }

    public static void showCreate(Window owner, String theme, Function<String, CompletableFuture<ActionResult>> onCreate) {
        show(owner, theme, "Create a group", "Enter a unique group name", "Create", onCreate);
    }

    public static void showJoin(Window owner, String theme, Function<String, CompletableFuture<ActionResult>> onJoin) {
        show(owner, theme, "Join a group", "Enter the group name to join", "Join", onJoin);
    }

    public static void showJoinByCode(Window owner, String theme, Function<String, CompletableFuture<ActionResult>> onJoinByCode) {
        show(owner, theme, "Join with invite code", "Enter the 12-character invite code", "Join", onJoinByCode);
    }

    private static void show(
            Window owner,
            String theme,
            String titleText,
            String promptText,
            String actionLabel,
            Function<String, CompletableFuture<ActionResult>> action) {

        Stage dialog = new Stage();
        dialog.initOwner(owner);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle(titleText);
        dialog.setResizable(false);

        Label title = new Label(titleText);
        title.getStyleClass().add("dialog-title");

        TextField nameField = new TextField();
        nameField.setPromptText(promptText);
        nameField.getStyleClass().add("auth-input");

        Label errorLabel = new Label();
        errorLabel.setWrapText(true);
        errorLabel.setVisible(false);
        errorLabel.setManaged(false);
        errorLabel.getStyleClass().add("inline-error");

        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().add("secondary-button");
        cancelBtn.setOnAction(e -> dialog.close());

        Button confirmBtn = new Button(actionLabel);
        confirmBtn.setDefaultButton(true);
        confirmBtn.getStyleClass().add("primary-button");
        HBox.setHgrow(confirmBtn, Priority.ALWAYS);
        confirmBtn.setMaxWidth(Double.MAX_VALUE);

        Runnable submit = () -> {
            String name = nameField.getText() != null ? nameField.getText().trim() : "";
            errorLabel.setVisible(false);
            errorLabel.setManaged(false);
            confirmBtn.setDisable(true);
            nameField.setDisable(true);

            action.apply(name).whenComplete((result, err) -> Platform.runLater(() -> {
                confirmBtn.setDisable(false);
                nameField.setDisable(false);
                if (err != null) {
                    errorLabel.setText(err.getMessage());
                    errorLabel.setVisible(true);
                    errorLabel.setManaged(true);
                } else if (result.success()) {
                    dialog.close();
                } else {
                    errorLabel.setText(result.message());
                    errorLabel.setVisible(true);
                    errorLabel.setManaged(true);
                }
            }));
        };

        confirmBtn.setOnAction(e -> submit.run());
        nameField.setOnAction(e -> submit.run());

        HBox buttons = new HBox(10, cancelBtn, confirmBtn);
        VBox root = new VBox(14, title, nameField, errorLabel, buttons);
        root.setPadding(new Insets(24));
        root.setPrefWidth(360);
        root.getStyleClass().add("dialog-root");

        Scene scene = new Scene(root);
        String themeCss = "light".equalsIgnoreCase(theme)
                ? "/com/surya/chat/client/css/theme-light.css"
                : "/com/surya/chat/client/css/theme-dark.css";
        scene.getStylesheets().addAll(
                Objects.requireNonNull(NewGroupDialog.class.getResource(themeCss)).toExternalForm(),
                Objects.requireNonNull(NewGroupDialog.class.getResource("/com/surya/chat/client/css/components.css")).toExternalForm()
        );
        dialog.setScene(scene);
        dialog.show();
    }
}
