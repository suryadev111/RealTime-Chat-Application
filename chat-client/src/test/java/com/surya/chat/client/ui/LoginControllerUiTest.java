package com.surya.chat.client.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.client.model.SessionState;
import com.surya.chat.client.net.ClientConnection;
import com.surya.chat.client.service.AuthService;
import com.surya.chat.client.util.Prefs;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoginControllerUiTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @BeforeAll
    static void initJavaFx() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        try {
            Platform.startup(latch::countDown);
        } catch (IllegalStateException alreadyStarted) {
            latch.countDown();
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS));
    }

    @Test
    void verifiesSpinnerInlineErrorRegisterEnterAndServerOff() throws Exception {
        Prefs prefs = new Prefs();
        String originalHost = prefs.getHost();
        int originalPort = prefs.getPort();
        boolean originalTls = prefs.isTlsEnabled();

        try (ServerSocket server = new ServerSocket(0)) {
            int testPort = server.getLocalPort();
            prefs.setHost("127.0.0.1");
            prefs.setPort(testPort);
            prefs.setTlsEnabled(false);

            // Background server handling: (1) delayed wrong password, (2) register + login
            Thread serverThread = new Thread(() -> {
                try {
                    // 1. Delayed wrong password
                    try (Socket s1 = server.accept();
                         BufferedReader in1 = new BufferedReader(new InputStreamReader(s1.getInputStream(), StandardCharsets.UTF_8));
                         PrintWriter out1 = new PrintWriter(new OutputStreamWriter(s1.getOutputStream(), StandardCharsets.UTF_8), true)) {
                        JsonNode hello1 = MAPPER.readTree(in1.readLine());
                        out1.println("{\"id\":\"" + hello1.path("id").asText() + "\",\"ok\":true,\"protocol\":2}");
                        JsonNode login1 = MAPPER.readTree(in1.readLine());
                        Thread.sleep(250);
                        out1.println("{\"id\":\"" + login1.path("id").asText() + "\",\"ok\":false,\"error\":\"INVALID_CREDENTIALS\",\"message\":\"Invalid username or password\"}");
                    }
                    // 2. Register then login
                    try (Socket s2 = server.accept();
                         BufferedReader in2 = new BufferedReader(new InputStreamReader(s2.getInputStream(), StandardCharsets.UTF_8));
                         PrintWriter out2 = new PrintWriter(new OutputStreamWriter(s2.getOutputStream(), StandardCharsets.UTF_8), true)) {
                        JsonNode hello2 = MAPPER.readTree(in2.readLine());
                        out2.println("{\"id\":\"" + hello2.path("id").asText() + "\",\"ok\":true,\"protocol\":2}");
                        JsonNode reg = MAPPER.readTree(in2.readLine());
                        assertEquals("REGISTER", reg.path("type").asText());
                        assertEquals("surya", reg.path("username").asText());
                        assertEquals("pass1234", reg.path("password").asText());
                        out2.println("{\"id\":\"" + reg.path("id").asText() + "\",\"ok\":true,\"username\":\"surya\"}");

                        JsonNode login2 = MAPPER.readTree(in2.readLine());
                        assertEquals("LOGIN", login2.path("type").asText());
                        assertEquals("surya", login2.path("username").asText());
                        assertEquals("pass1234", login2.path("password").asText());
                        out2.println("{\"id\":\"" + login2.path("id").asText() + "\",\"ok\":true,\"username\":\"surya\"}");
                    }
                } catch (Exception ignored) {
                }
            }, "ui-test-server");
            serverThread.setDaemon(true);
            serverThread.start();

            AtomicReference<ClientConnection> authedConn = new AtomicReference<>();
            CountDownLatch authedLatch = new CountDownLatch(1);
            AtomicReference<Parent> rootRef = new AtomicReference<>();

            runOnFx(() -> {
                try {
                    FXMLLoader loader = new FXMLLoader(
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/fxml/login.fxml"))
                    );
                    Parent root = loader.load();
                    LoginController controller = loader.getController();
                    SessionState state = new SessionState();
                    controller.init(
                            prefs,
                            new AuthService(),
                            state,
                            conn -> {
                                authedConn.set(conn);
                                try {
                                    Parent main = FXMLLoader.load(
                                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/fxml/main.fxml"))
                                    );
                                    assertNotNull(main);
                                } catch (Exception e) {
                                    throw new RuntimeException(e);
                                }
                                authedLatch.countDown();
                            },
                            null,
                            null
                    );
                    Scene scene = new Scene(root, 960, 640);
                    scene.getStylesheets().addAll(
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/theme-dark.css")).toExternalForm(),
                            Objects.requireNonNull(getClass().getResource("/com/surya/chat/client/css/components.css")).toExternalForm()
                    );
                    Stage stage = new Stage();
                    stage.setScene(scene);
                    stage.show();
                    rootRef.set(root);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });

            Parent root = rootRef.get();
            Button loginTab = (Button) root.lookup("#loginTabButton");
            Button registerTab = (Button) root.lookup("#registerTabButton");
            TextField usernameField = (TextField) root.lookup("#usernameField");
            PasswordField passwordField = (PasswordField) root.lookup("#passwordField");
            Label errorLabel = (Label) root.lookup("#errorLabel");
            Button submitButton = (Button) root.lookup("#submitButton");
            ProgressIndicator spinner = (ProgressIndicator) submitButton.getGraphic();
            Label footer = (Label) root.lookup("#serverFooterLabel");

            // 1. Initial mockup state
            runOnFx(() -> {
                assertTrue(loginTab.getStyleClass().contains("mode-toggle-btn-active"));
                assertEquals("Log in", submitButton.getText());
                assertEquals("Server: 127.0.0.1:" + testPort, footer.getText());
                assertTrue(errorLabel.isManaged());
                assertTrue(errorLabel.getText().isEmpty());

                // Trigger wrong password and check spinner/disabled state immediately
                usernameField.setText("surya");
                passwordField.setText("wrong");
                submitButton.fire();
                assertTrue(submitButton.isDisabled());
                assertTrue(spinner.isVisible());
            });

            // Wait for delayed ERROR response
            waitUntil(() -> !submitButton.isDisabled() && !errorLabel.getText().isEmpty(), 3000);
            runOnFx(() -> {
                assertFalse(spinner.isVisible());
                assertEquals("Invalid username or password", errorLabel.getText());
            });

            // 2. Switch to Register mode: short password shows inline error without hitting server, then valid register succeeds
            runOnFx(() -> {
                registerTab.fire();
                assertEquals("Register", submitButton.getText());
                assertTrue(registerTab.getStyleClass().contains("mode-toggle-btn-active"));
                assertTrue(errorLabel.getText().isEmpty());

                usernameField.setText("surya");
                passwordField.setText("short");
                submitButton.fire();
                assertFalse(submitButton.isDisabled());
                assertEquals("Password must be 8 to 72 characters", errorLabel.getText());

                passwordField.setText("pass1234");
                passwordField.fireEvent(new ActionEvent());
            });

            assertTrue(authedLatch.await(3, TimeUnit.SECONDS));
            assertNotNull(authedConn.get());
            authedConn.get().close();

            // 3. Stop server and verify server-off inline error + button re-enabled
            server.close();
            runOnFx(() -> {
                loginTab.fire();
                usernameField.setText("surya");
                passwordField.setText("pass1234");
                submitButton.fire();
            });

            waitUntil(() -> !submitButton.isDisabled() && !errorLabel.getText().isEmpty(), 3000);
            runOnFx(() -> {
                assertFalse(submitButton.isDisabled());
                assertFalse(spinner.isVisible());
                assertTrue(errorLabel.getText().contains("Connection refused at 127.0.0.1:" + testPort));
            });
        } finally {
            prefs.setHost(originalHost);
            prefs.setPort(originalPort);
            prefs.setTlsEnabled(originalTls);
        }
    }

    private static void runOnFx(Runnable action) throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                action.run();
                done.complete(null);
            } catch (Throwable t) {
                done.completeExceptionally(t);
            }
        });
        done.get(5, TimeUnit.SECONDS);
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            CompletableFuture<Boolean> res = new CompletableFuture<>();
            Platform.runLater(() -> res.complete(condition.getAsBoolean()));
            if (res.get(2, TimeUnit.SECONDS)) {
                return;
            }
            Thread.sleep(30);
        }
        throw new AssertionError("Timed out waiting for UI condition");
    }
}
