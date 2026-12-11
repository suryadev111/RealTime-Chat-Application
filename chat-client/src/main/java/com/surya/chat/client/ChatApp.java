package com.surya.chat.client;

import com.surya.chat.client.model.SessionState;
import com.surya.chat.client.net.ClientConnection;
import com.surya.chat.client.service.AuthService;
import com.surya.chat.client.service.ChatService;
import com.surya.chat.client.ui.LoginController;
import com.surya.chat.client.ui.MainController;
import com.surya.chat.client.util.NotificationHelper;
import com.surya.chat.client.util.Prefs;
import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * JavaFX entry point for the Real-Time Chat desktop client.
 */
public class ChatApp extends Application {

    private Stage primaryStage;
    private Prefs prefs;
    private SessionState sessionState;
    private ClientConnection activeConnection;
    private ChatService activeChatService;
    private final List<String> earlyLines = new ArrayList<>();

    @Override
    public void start(Stage stage) throws IOException {
        this.primaryStage = stage;
        this.prefs = new Prefs();
        this.sessionState = new SessionState();

        stage.setMinWidth(900);
        stage.setMinHeight(600);
        stage.setOnCloseRequest(event -> closeConnection());
        showLoginScene(null);
        stage.show();
    }

    private void showLoginScene(String initialError) throws IOException {
        synchronized (earlyLines) {
            earlyLines.clear();
        }
        FXMLLoader loader = new FXMLLoader(
                Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/fxml/login.fxml"))
        );
        Parent root = loader.load();

        LoginController controller = loader.getController();
        controller.init(
                prefs,
                new AuthService(),
                sessionState,
                this::onLoginSuccess,
                this::onIncomingLine,
                this::onDisconnected
        );
        if (initialError != null && !initialError.isBlank()) {
            controller.showError(initialError);
        }

        Scene scene = new Scene(root, 960, 640);
        applyThemeStylesheets(scene);
        primaryStage.setTitle("RealTime Chat");
        primaryStage.setScene(scene);
    }

    private void onIncomingLine(String line) {
        ChatService service = this.activeChatService;
        if (service != null) {
            service.handleServerLine(line);
        } else {
            synchronized (earlyLines) {
                if (this.activeChatService != null) {
                    this.activeChatService.handleServerLine(line);
                } else {
                    earlyLines.add(line);
                }
            }
        }
    }

    private void onDisconnected(String reason) {
        ChatService service = this.activeChatService;
        if (service != null) {
            service.handleDisconnect(reason);
        }
    }

    private void onLoginSuccess(ClientConnection connection) {
        this.activeConnection = connection;
        try {
            showMainScene();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load main scene", e);
        }
    }

    private void showMainScene() throws IOException {
        FXMLLoader loader = new FXMLLoader(
                Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/fxml/main.fxml"))
        );
        Parent root = loader.load();
        MainController controller = loader.getController();

        ChatService chatService = new ChatService(
                sessionState,
                activeConnection,
                new AuthService(),
                1000L,
                controller::showErrorNotice,
                controller::onConnectionLost,
                controller::onReconnecting,
                controller::onReconnected,
                errMsg -> {
                    this.activeChatService = null;
                    this.activeConnection = null;
                    try {
                        showLoginScene(errMsg);
                    } catch (IOException e) {
                        throw new IllegalStateException("Failed to return to login scene", e);
                    }
                }
        );

        synchronized (earlyLines) {
            this.activeChatService = chatService;
            for (String line : earlyLines) {
                chatService.handleServerLine(line);
            }
            earlyLines.clear();
        }
        chatService.setOnMessageNotification(() -> NotificationHelper.notifyIfUnfocused(primaryStage, prefs));

        Scene scene = new Scene(root, 1040, 660);
        applyThemeStylesheets(scene);

        controller.init(sessionState, chatService, prefs, () -> applyThemeStylesheets(scene), () -> {
            this.activeChatService = null;
            this.activeConnection = null;
            try {
                showLoginScene(null);
            } catch (IOException e) {
                throw new IllegalStateException("Failed to return to login scene", e);
            }
        });
        chatService.requestOnlineUsers();
        chatService.requestAllUsers();
        chatService.requestGroups();
        chatService.setSendReadReceipts(prefs.isSendReadReceipts());

        primaryStage.setTitle("RealTime Chat - " + sessionState.getCurrentUsername());
        primaryStage.setScene(scene);
    }

    private void applyThemeStylesheets(Scene scene) {
        String themeCss = "light".equalsIgnoreCase(prefs.getTheme())
                ? "/com/surya/chat/client/css/theme-light.css"
                : "/com/surya/chat/client/css/theme-dark.css";
        scene.getStylesheets().clear();
        scene.getStylesheets().addAll(
                Objects.requireNonNull(getClass().getResource(themeCss)).toExternalForm(),
                Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/components.css")).toExternalForm()
        );
    }

    private void closeConnection() {
        if (activeChatService != null) {
            activeChatService.shutdown();
            activeChatService = null;
            activeConnection = null;
        } else if (activeConnection != null) {
            activeConnection.close();
            activeConnection = null;
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}
