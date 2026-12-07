package com.surya.chat.client.service;

import com.surya.chat.client.net.ClientConnection;
import com.surya.chat.client.net.ServerMessage;
import com.surya.chat.client.net.ServerMessageParser;

import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Handles TCP connection + REGISTER/LOGIN protocol flows off the JavaFX thread.
 */
public class AuthService {

    public record AuthResult(boolean success, String username, String errorMessage, ClientConnection connection) {
        public static AuthResult ok(String username, ClientConnection connection) {
            return new AuthResult(true, username, null, connection);
        }

        public static AuthResult fail(String errorMessage) {
            return new AuthResult(false, null, errorMessage, null);
        }
    }

    private enum PendingStep {
        NONE,
        REGISTER_THEN_LOGIN,
        LOGIN
    }

    /**
     * Connects to {@code host:port} and executes either LOGIN or REGISTER (followed by LOGIN).
     * This method performs blocking socket connect I/O and MUST be called from a background thread.
     */
    public AuthResult authenticate(
            String host,
            int port,
            String username,
            String password,
            boolean registerMode,
            Consumer<String> onPostLoginLine,
            Consumer<String> onPostLoginDisconnect) {

        Objects.requireNonNull(username, "username must not be null");
        Objects.requireNonNull(password, "password must not be null");

        if (username.isBlank() || password.isEmpty()) {
            return AuthResult.fail("Username and password are required");
        }
        if (username.contains("|") || username.contains(",") || username.chars().anyMatch(Character::isWhitespace)) {
            return AuthResult.fail("Username cannot contain spaces, '|', or ','");
        }
        if (password.contains("|")) {
            return AuthResult.fail("Password cannot contain '|'");
        }

        CompletableFuture<AuthResult> future = new CompletableFuture<>();
        AtomicReference<PendingStep> stepRef = new AtomicReference<>(
                registerMode ? PendingStep.REGISTER_THEN_LOGIN : PendingStep.LOGIN
        );
        AtomicReference<ClientConnection> connRef = new AtomicReference<>();

        ClientConnection connection = new ClientConnection(
                line -> {
                    if (future.isDone()) {
                        if (onPostLoginLine != null) {
                            onPostLoginLine.accept(line);
                        }
                        return;
                    }
                    handleAuthLine(line, username, password, stepRef, connRef.get(), future);
                },
                reason -> {
                    if (!future.isDone()) {
                        future.complete(AuthResult.fail("Disconnected from server: " + reason));
                    } else if (onPostLoginDisconnect != null) {
                        onPostLoginDisconnect.accept(reason);
                    }
                }
        );
        connRef.set(connection);

        try {
            connection.connect(host, port);
        } catch (IOException e) {
            return AuthResult.fail("Cannot reach server at " + host + ":" + port + ". Make sure the server is running.");
        }

        try {
            if (registerMode) {
                connection.send("REGISTER|" + username + "|" + password);
            } else {
                connection.send("LOGIN|" + username + "|" + password);
            }
            AuthResult result = future.get();
            if (!result.success()) {
                connection.close();
            }
            return result;
        } catch (Exception e) {
            connection.close();
            return AuthResult.fail("Authentication failed: " + e.getMessage());
        }
    }

    private void handleAuthLine(
            String line,
            String username,
            String password,
            AtomicReference<PendingStep> stepRef,
            ClientConnection connection,
            CompletableFuture<AuthResult> future) {
        ServerMessage msg;
        try {
            msg = ServerMessageParser.parse(line);
        } catch (IllegalArgumentException e) {
            future.complete(AuthResult.fail("Unexpected server response"));
            return;
        }

        if (msg instanceof ServerMessage.Error err) {
            stepRef.set(PendingStep.NONE);
            future.complete(AuthResult.fail(err.reason()));
            return;
        }

        if (msg instanceof ServerMessage.Ok) {
            PendingStep current = stepRef.get();
            if (current == PendingStep.REGISTER_THEN_LOGIN) {
                stepRef.set(PendingStep.LOGIN);
                connection.send("LOGIN|" + username + "|" + password);
            } else if (current == PendingStep.LOGIN) {
                stepRef.set(PendingStep.NONE);
                future.complete(AuthResult.ok(username, connection));
            }
        }
    }
}
