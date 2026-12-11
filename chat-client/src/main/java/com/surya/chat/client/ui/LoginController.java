package com.surya.chat.client.ui;

import com.surya.chat.client.model.SessionState;
import com.surya.chat.client.net.ClientConnection;
import com.surya.chat.client.service.AuthService;
import com.surya.chat.client.service.AuthService.AuthResult;
import com.surya.chat.client.util.Prefs;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.fxml.FXML;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.TextField;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * Controller for {@code login.fxml}: handles Log in / Register mode toggle,
 * background TCP authentication, spinner state, and inline error feedback.
 */
public class LoginController {

    @FXML
    private Label titleLabel;
    @FXML
    private Label subtitleLabel;
    @FXML
    private Button loginTabButton;
    @FXML
    private Button registerTabButton;
    @FXML
    private TextField usernameField;
    @FXML
    private PasswordField passwordField;
    @FXML
    private Label errorLabel;
    @FXML
    private Button submitButton;
    @FXML
    private ProgressIndicator loadingSpinner;
    @FXML
    private Label serverFooterLabel;

    private Prefs prefs;
    private AuthService authService;
    private SessionState sessionState;
    private Consumer<ClientConnection> onAuthSuccess;
    private Consumer<String> onPostLoginLine;
    private Consumer<String> onPostLoginDisconnect;

    private boolean registerMode = false;

    public void init(
            Prefs prefs,
            AuthService authService,
            SessionState sessionState,
            Consumer<ClientConnection> onAuthSuccess,
            Consumer<String> onPostLoginLine,
            Consumer<String> onPostLoginDisconnect) {
        this.prefs = prefs;
        this.authService = authService;
        this.sessionState = sessionState;
        this.onAuthSuccess = onAuthSuccess;
        this.onPostLoginLine = onPostLoginLine;
        this.onPostLoginDisconnect = onPostLoginDisconnect;

        serverFooterLabel.setText("Server: " + prefs.getHost() + ":" + prefs.getPort());
    }

    @FXML
    private void onSelectLoginMode() {
        setRegisterMode(false);
    }

    @FXML
    private void onSelectRegisterMode() {
        setRegisterMode(true);
    }

    @FXML
    private void onOpenSettings() {
        if (prefs == null || submitButton == null || submitButton.getScene() == null) {
            return;
        }
        Scene scene = submitButton.getScene();
        SettingsDialog.show(scene.getWindow(), prefs, () -> {
            String themeCss = "light".equalsIgnoreCase(prefs.getTheme())
                    ? "/com/surya/chat/client/css/theme-light.css"
                    : "/com/surya/chat/client/css/theme-dark.css";
            scene.getStylesheets().setAll(
                    Objects.requireNonNull(getClass().getResource(themeCss)).toExternalForm(),
                    Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/components.css")).toExternalForm()
            );
        });
        serverFooterLabel.setText("Server: " + prefs.getHost() + ":" + prefs.getPort());
        clearError();
    }

    private void setRegisterMode(boolean register) {
        this.registerMode = register;
        clearError();

        if (register) {
            titleLabel.setText("Create account");
            subtitleLabel.setText("Register to start chatting");
            submitButton.setText("Register");
            loginTabButton.getStyleClass().remove("mode-toggle-btn-active");
            if (!registerTabButton.getStyleClass().contains("mode-toggle-btn-active")) {
                registerTabButton.getStyleClass().add("mode-toggle-btn-active");
            }
        } else {
            titleLabel.setText("Welcome back");
            subtitleLabel.setText("Sign in to start chatting");
            submitButton.setText("Log in");
            registerTabButton.getStyleClass().remove("mode-toggle-btn-active");
            if (!loginTabButton.getStyleClass().contains("mode-toggle-btn-active")) {
                loginTabButton.getStyleClass().add("mode-toggle-btn-active");
            }
        }
    }

    @FXML
    private void onSubmit() {
        clearError();
        String username = usernameField.getText() != null ? usernameField.getText().trim() : "";
        String password = passwordField.getText() != null ? passwordField.getText() : "";
        String host = prefs.getHost();
        int port = prefs.getPort();
        boolean useTls = prefs.isTlsEnabled();
        String trustedCertPath = prefs.getTrustedCertPath();
        boolean isRegister = registerMode;

        String validationError = AuthService.validateCredentials(username, password, isRegister);
        if (validationError != null) {
            showError(validationError);
            return;
        }

        setLoading(true);
        passwordField.clear();

        Task<AuthResult> authTask = new Task<>() {
            @Override
            protected AuthResult call() {
                return authService.authenticate(
                        host,
                        port,
                        useTls,
                        trustedCertPath,
                        username,
                        password,
                        isRegister,
                        onPostLoginLine,
                        onPostLoginDisconnect
                );
            }
        };

        authTask.setOnSucceeded(event -> Platform.runLater(() -> {
            setLoading(false);
            AuthResult result = authTask.getValue();
            if (result.success()) {
                sessionState.setCurrentUsername(result.username());
                sessionState.setSessionToken(result.token());
                sessionState.setServerEndpoint(host, port, useTls, trustedCertPath);
            sessionState.setFilePort(prefs.getFilePort());
                sessionState.setConnected(true);
                if (onAuthSuccess != null) {
                    onAuthSuccess.accept(result.connection());
                }
            } else {
                showError(result.errorMessage());
            }
        }));

        authTask.setOnFailed(event -> Platform.runLater(() -> {
            setLoading(false);
            Throwable ex = authTask.getException();
            showError(ex != null && ex.getMessage() != null ? ex.getMessage() : "Unable to connect to server");
        }));

        Thread worker = new Thread(authTask, "chat-auth-worker");
        worker.setDaemon(true);
        worker.start();
    }

    private void setLoading(boolean loading) {
        submitButton.setDisable(loading);
        loginTabButton.setDisable(loading);
        registerTabButton.setDisable(loading);
        usernameField.setDisable(loading);
        passwordField.setDisable(loading);
        loadingSpinner.setVisible(loading);
        loadingSpinner.setManaged(loading);
    }

    public void showError(String message) {
        errorLabel.setText(message != null ? message : "Unknown error");
    }

    private void clearError() {
        errorLabel.setText("");
    }
}
