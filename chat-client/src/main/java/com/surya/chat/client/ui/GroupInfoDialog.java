package com.surya.chat.client.ui;

import com.surya.chat.client.model.Conversation;
import com.surya.chat.client.net.ServerMessage.GroupMemberItem;
import com.surya.chat.client.net.ServerMessage.GroupPinItem;
import com.surya.chat.client.service.ChatService;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.Objects;
import java.util.function.LongConsumer;

/**
 * Modal Group Info dialog showing group metadata, member list with roles &amp; online status,
 * admin-only invite code management, pinned messages, mute toggle, and leave action.
 */
public final class GroupInfoDialog {

    private GroupInfoDialog() {
    }

    public static void show(
            Window owner,
            String theme,
            Conversation conversation,
            String currentUsername,
            ChatService chatService,
            LongConsumer onJumpToMessage) {

        chatService.requestGroupMembers(conversation.getId());
        chatService.requestGroupPins(conversation.getId());

        Stage dialog = new Stage();
        dialog.initOwner(owner);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("Group Info");
        dialog.setResizable(true);
        dialog.setMinWidth(520);
        dialog.setMinHeight(560);

        Label title = new Label("Group Info");
        title.getStyleClass().add("dialog-title");

        Label roleBadge = new Label();
        roleBadge.getStyleClass().add("role-badge");
        Runnable syncRoleBadge = () -> {
            boolean admin = conversation.isAdmin();
            roleBadge.setText("Your role: " + conversation.getRole());
            roleBadge.getStyleClass().remove("role-badge-admin");
            if (admin) {
                roleBadge.getStyleClass().add("role-badge-admin");
            }
        };
        syncRoleBadge.run();

        HBox headerRow = new HBox(10, title, new Region(), roleBadge);
        HBox.setHgrow(headerRow.getChildren().get(1), Priority.ALWAYS);
        headerRow.setAlignment(Pos.CENTER_LEFT);

        Label errorLabel = new Label();
        errorLabel.setWrapText(true);
        errorLabel.setVisible(false);
        errorLabel.setManaged(false);
        errorLabel.getStyleClass().add("inline-error");

        // Group name & description (editable for admins)
        TextField nameField = new TextField(conversation.getId());
        nameField.getStyleClass().add("auth-input");
        TextField descField = new TextField(conversation.getDescription());
        descField.setPromptText("Group description (optional)");
        descField.getStyleClass().add("auth-input");
        Button saveInfoBtn = new Button("Save info");
        saveInfoBtn.getStyleClass().add("secondary-button");

        Label readOnlyName = new Label(conversation.getId());
        readOnlyName.getStyleClass().add("header-name");
        Label readOnlyDesc = new Label();
        readOnlyDesc.setWrapText(true);
        readOnlyDesc.getStyleClass().add("conversation-preview");

        VBox adminInfoBox = new VBox(6,
                label("Group name", "field-label"), nameField,
                label("Description", "field-label"), descField,
                saveInfoBtn);
        VBox memberInfoBox = new VBox(4, readOnlyName, readOnlyDesc);

        saveInfoBtn.setOnAction(e -> {
            errorLabel.setVisible(false);
            errorLabel.setManaged(false);
            chatService.updateGroupInfo(conversation.getId(), nameField.getText().trim(), descField.getText().trim())
                    .thenAccept(res -> Platform.runLater(() -> {
                        if (!res.success()) {
                            errorLabel.setText(res.message());
                            errorLabel.setVisible(true);
                            errorLabel.setManaged(true);
                        }
                    }));
        });

        // Mute toggle
        CheckBox muteCheck = new CheckBox("Mute notifications");
        muteCheck.setSelected(conversation.isMuted());
        muteCheck.getStyleClass().add("settings-checkbox");
        muteCheck.setOnAction(e -> chatService.setGroupMuted(conversation.getId(), muteCheck.isSelected()));

        // Invite code section (admins only)
        Label inviteTitle = label("Invite code", "group-info-section-title");
        Label inviteCodeLabel = new Label();
        inviteCodeLabel.getStyleClass().add("field-label");
        Button copyInviteBtn = new Button("Copy");
        copyInviteBtn.getStyleClass().add("secondary-button");
        Button regenInviteBtn = new Button("Regenerate");
        regenInviteBtn.getStyleClass().add("secondary-button");
        HBox inviteRow = new HBox(8, inviteCodeLabel, new Region(), copyInviteBtn, regenInviteBtn);
        HBox.setHgrow(inviteRow.getChildren().get(1), Priority.ALWAYS);
        inviteRow.setAlignment(Pos.CENTER_LEFT);
        VBox inviteSection = new VBox(6, inviteTitle, inviteRow);

        copyInviteBtn.setOnAction(e -> {
            String code = conversation.getInviteCode();
            if (code != null && !code.isEmpty()) {
                ClipboardContent content = new ClipboardContent();
                content.putString(code);
                Clipboard.getSystemClipboard().setContent(content);
            }
        });
        regenInviteBtn.setOnAction(e -> chatService.fetchGroupInviteCode(conversation.getId(), true));

        // Add member bar (admins only)
        TextField addMemberField = new TextField();
        addMemberField.setPromptText("Add username");
        addMemberField.getStyleClass().add("auth-input");
        HBox.setHgrow(addMemberField, Priority.ALWAYS);
        Button addMemberBtn = new Button("Add");
        addMemberBtn.getStyleClass().add("secondary-button");
        HBox addMemberRow = new HBox(8, addMemberField, addMemberBtn);
        addMemberRow.setAlignment(Pos.CENTER_LEFT);
        addMemberBtn.setOnAction(e -> {
            String target = addMemberField.getText() != null ? addMemberField.getText().trim() : "";
            if (target.isEmpty()) {
                return;
            }
            errorLabel.setVisible(false);
            errorLabel.setManaged(false);
            chatService.addGroupMember(conversation.getId(), target).thenAccept(res -> Platform.runLater(() -> {
                if (res.success()) {
                    addMemberField.clear();
                } else {
                    errorLabel.setText(res.message());
                    errorLabel.setVisible(true);
                    errorLabel.setManaged(true);
                }
            }));
        });

        // Members list (sizes to content up to max height, then scrolls internally)
        Label membersTitle = label("Members", "group-info-section-title");
        ListView<GroupMemberItem> membersList = new ListView<>(conversation.getMembers());
        membersList.setFixedCellSize(40);
        var membersHeight = Bindings.min(200.0,
                Bindings.max(44.0, Bindings.size(conversation.getMembers()).multiply(40.0).add(4.0)));
        membersList.prefHeightProperty().bind(membersHeight);
        membersList.minHeightProperty().bind(membersHeight);
        membersList.maxHeightProperty().bind(membersHeight);
        membersList.getStyleClass().addAll("sidebar-list", "group-info-list");
        membersList.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(GroupMemberItem item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setGraphic(null);
                    setText(null);
                    return;
                }
                Circle dot = new Circle(4);
                dot.getStyleClass().add(item.online() ? "status-dot-online" : "status-dot-offline");
                Label nameLbl = new Label(item.user());
                nameLbl.getStyleClass().add("conversation-name");
                Label roleLbl = new Label(item.role());
                roleLbl.getStyleClass().add("role-badge");
                if ("ADMIN".equals(item.role())) {
                    roleLbl.getStyleClass().add("role-badge-admin");
                }
                Region spacer = new Region();
                HBox.setHgrow(spacer, Priority.ALWAYS);
                HBox row = new HBox(8, dot, nameLbl, roleLbl, spacer);
                row.setAlignment(Pos.CENTER_LEFT);
                row.getStyleClass().add("member-row");

                boolean canManage = conversation.isAdmin() && !item.user().equals(currentUsername);
                if (canManage) {
                    boolean targetIsAdmin = "ADMIN".equals(item.role());
                    Button roleBtn = new Button(targetIsAdmin ? "Demote" : "Promote");
                    roleBtn.getStyleClass().add("section-action-button");
                    roleBtn.setOnAction(ev -> chatService.setGroupRole(
                            conversation.getId(), item.user(), targetIsAdmin ? "MEMBER" : "ADMIN")
                            .thenAccept(r -> {
                                if (!r.success()) {
                                    Platform.runLater(() -> {
                                        errorLabel.setText(r.message());
                                        errorLabel.setVisible(true);
                                        errorLabel.setManaged(true);
                                    });
                                }
                            }));
                    Button removeBtn = new Button("Remove");
                    removeBtn.getStyleClass().add("leave-button");
                    removeBtn.setOnAction(ev -> chatService.removeGroupMember(conversation.getId(), item.user())
                            .thenAccept(r -> {
                                if (!r.success()) {
                                    Platform.runLater(() -> {
                                        errorLabel.setText(r.message());
                                        errorLabel.setVisible(true);
                                        errorLabel.setManaged(true);
                                    });
                                }
                            }));
                    row.getChildren().addAll(roleBtn, removeBtn);
                }
                setGraphic(row);
                setText(null);
            }
        });

        // Pinned messages list
        Label pinsTitle = label("Pinned messages", "group-info-section-title");
        ListView<GroupPinItem> pinsList = new ListView<>(conversation.getPins());
        pinsList.setFixedCellSize(52);
        var pinsHeight = Bindings.min(150.0,
                Bindings.max(54.0, Bindings.size(conversation.getPins()).multiply(52.0).add(4.0)));
        pinsList.prefHeightProperty().bind(pinsHeight);
        pinsList.minHeightProperty().bind(pinsHeight);
        pinsList.maxHeightProperty().bind(pinsHeight);
        pinsList.getStyleClass().addAll("sidebar-list", "group-info-list");
        pinsList.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(GroupPinItem item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setGraphic(null);
                    setText(null);
                    return;
                }
                Label textLbl = new Label(item.sender() + ": " + item.preview());
                textLbl.getStyleClass().add("conversation-name");
                textLbl.setMaxWidth(440);
                Label metaLbl = new Label("Pinned by " + item.pinnedBy());
                metaLbl.getStyleClass().add("conversation-preview");
                VBox col = new VBox(2, textLbl, metaLbl);
                HBox.setHgrow(col, Priority.ALWAYS);
                HBox row = new HBox(8, col);
                row.setAlignment(Pos.CENTER_LEFT);
                row.setOnMouseClicked(ev -> {
                    if (onJumpToMessage != null) {
                        onJumpToMessage.accept(item.messageId());
                        dialog.close();
                    }
                });
                if (conversation.isAdmin()) {
                    Button unpinBtn = new Button("Unpin");
                    unpinBtn.getStyleClass().add("section-action-button");
                    unpinBtn.setOnAction(ev -> chatService.pinGroupMessage(conversation.getId(), item.messageId(), false));
                    row.getChildren().add(unpinBtn);
                }
                setGraphic(row);
                setText(null);
            }
        });

        Button leaveBtn = new Button("Leave group");
        leaveBtn.getStyleClass().add("leave-button");
        leaveBtn.setOnAction(e -> chatService.leaveGroup(conversation.getId()).thenAccept(r -> Platform.runLater(() -> {
            if (r.success()) {
                dialog.close();
            } else {
                errorLabel.setText(r.message());
                errorLabel.setVisible(true);
                errorLabel.setManaged(true);
            }
        })));

        Button closeBtn = new Button("Close");
        closeBtn.getStyleClass().add("secondary-button");
        closeBtn.setOnAction(e -> dialog.close());
        HBox footerRow = new HBox(10, leaveBtn, new Region(), closeBtn);
        HBox.setHgrow(footerRow.getChildren().get(1), Priority.ALWAYS);

        Runnable syncAdminVisibility = () -> {
            boolean admin = conversation.isAdmin();
            adminInfoBox.setVisible(admin);
            adminInfoBox.setManaged(admin);
            memberInfoBox.setVisible(!admin);
            memberInfoBox.setManaged(!admin);
            inviteSection.setVisible(admin);
            inviteSection.setManaged(admin);
            addMemberRow.setVisible(admin);
            addMemberRow.setManaged(admin);
            readOnlyName.setText(conversation.getId());
            readOnlyDesc.setText(conversation.getDescription().isEmpty() ? "No description" : conversation.getDescription());
            if (admin && conversation.getInviteCode().isEmpty()) {
                chatService.fetchGroupInviteCode(conversation.getId(), false);
            }
            inviteCodeLabel.setText(conversation.getInviteCode().isEmpty() ? "Loading..." : conversation.getInviteCode());
            syncRoleBadge.run();
            membersList.refresh();
            pinsList.refresh();
        };
        syncAdminVisibility.run();

        conversation.roleProperty().addListener((obs, o, n) -> syncAdminVisibility.run());
        conversation.inviteCodeProperty().addListener((obs, o, n) -> inviteCodeLabel.setText(n != null && !n.isEmpty() ? n : "Loading..."));
        conversation.displayNameProperty().addListener((obs, o, n) -> {
            nameField.setText(n);
            readOnlyName.setText(n);
        });
        conversation.descriptionProperty().addListener((obs, o, n) -> {
            descField.setText(n);
            readOnlyDesc.setText(n == null || n.isEmpty() ? "No description" : n);
        });

        VBox content = new VBox(10,
                headerRow,
                adminInfoBox,
                memberInfoBox,
                muteCheck,
                inviteSection,
                membersTitle,
                addMemberRow,
                membersList,
                pinsTitle,
                pinsList,
                errorLabel);
        content.setPadding(new Insets(20, 20, 12, 20));
        content.getStyleClass().add("dialog-root");
        content.setPrefWidth(600);

        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("dialog-root");

        footerRow.setPadding(new Insets(10, 20, 16, 20));
        footerRow.getStyleClass().add("group-info-footer");

        BorderPane root = new BorderPane();
        root.getStyleClass().add("dialog-root");
        root.setCenter(scroll);
        root.setBottom(footerRow);

        Scene scene = new Scene(root, 640, 720);
        String themeCss = "light".equalsIgnoreCase(theme)
                ? "/com/surya/chat/client/css/theme-light.css"
                : "/com/surya/chat/client/css/theme-dark.css";
        scene.getStylesheets().addAll(
                Objects.requireNonNull(GroupInfoDialog.class.getResource(themeCss)).toExternalForm(),
                Objects.requireNonNull(GroupInfoDialog.class.getResource("/com/surya/chat/client/css/components.css")).toExternalForm()
        );
        dialog.setScene(scene);
        dialog.show();
    }

    private static Label label(String text, String styleClass) {
        Label l = new Label(text);
        l.getStyleClass().add(styleClass);
        return l;
    }
}
