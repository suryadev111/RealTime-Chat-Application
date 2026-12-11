package com.surya.chat.client.service;

import com.surya.chat.client.net.ClientConnection;
import com.surya.chat.client.net.RequestTracker;
import com.surya.chat.client.net.ServerMessage;
import com.surya.chat.client.net.ServerMessageParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Handles TCP connection + Protocol v2 HELLO handshake and REGISTER/LOGIN flows off the JavaFX thread.
 */
public class AuthService {

    public record AuthResult(
            boolean success,
            String username,
            String token,
            String errorCode,
            String errorMessage,
            ClientConnection connection) {
        public static AuthResult ok(String username, ClientConnection connection) {
            return new AuthResult(true, username, null, null, null, connection);
        }

        public static AuthResult ok(String username, String token, ClientConnection connection) {
            return new AuthResult(true, username, token, null, null, connection);
        }

        public static AuthResult fail(String errorMessage) {
            return new AuthResult(false, null, null, null, errorMessage, null);
        }

        public static AuthResult fail(String errorCode, String errorMessage) {
            return new AuthResult(false, null, null, errorCode, errorMessage, null);
        }
    }

    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9_.-]{3,30}$");

    public static String validateCredentials(String username, String password, boolean registerMode) {
        if (username == null || username.isBlank() || !USERNAME_PATTERN.matcher(username).matches()) {
            return "Username must be 3 to 30 characters using letters, digits, dot, dash or underscore";
        }
        if (password == null || password.isEmpty()) {
            return "Password is required";
        }
        if (registerMode) {
            if (password.length() < 8 || password.length() > 72) {
                return "Password must be 8 to 72 characters";
            }
            if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
                return "Password must not exceed 72 UTF-8 bytes";
            }
        }
        return null;
    }

    public record TestResult(boolean success, String message) {
        public static TestResult ok(String message) {
            return new TestResult(true, message);
        }

        public static TestResult fail(String message) {
            return new TestResult(false, message);
        }
    }

    /**
     * Tests connectivity + HELLO + PING (without logging in) and returns the negotiated TLS protocol or error.
     */
    public TestResult testConnection(String host, int port, boolean useTls, String trustedCertPath) {
        try (RequestTracker tracker = new RequestTracker(5_000L)) {
            java.util.concurrent.atomic.AtomicReference<String> earlyDisconnect = new java.util.concurrent.atomic.AtomicReference<>();
            ClientConnection conn = new ClientConnection(
                    line -> {
                        try {
                            ServerMessage msg = ServerMessageParser.parse(line);
                            if (msg instanceof ServerMessage.Reply reply) {
                                tracker.complete(reply);
                            }
                        } catch (IllegalArgumentException ignored) {
                        }
                    },
                    reason -> {
                        earlyDisconnect.compareAndSet(null, reason);
                        tracker.failAll("Disconnected from server: " + reason);
                    }
            );
            try {
                conn.connect(host, port, useTls, trustedCertPath);
            } catch (IOException e) {
                return TestResult.fail(e.getMessage() != null ? e.getMessage() : "Connection failed");
            }
            try {
                String helloId = tracker.nextId();
                CompletableFuture<ServerMessage.Reply> helloFuture = tracker.register(helloId);
                conn.send(ServerMessageParser.buildHello(helloId, "javafx"));
                ServerMessage.Reply helloReply = helloFuture.get(5, TimeUnit.SECONDS);
                if (!helloReply.ok()) {
                    conn.close();
                    return TestResult.fail(helloReply.message() != null ? helloReply.message() : "Unsupported protocol");
                }

                String pingId = tracker.nextId();
                CompletableFuture<ServerMessage.Reply> pingFuture = tracker.register(pingId);
                conn.send(ServerMessageParser.buildPing(pingId));
                ServerMessage.Reply pingReply = pingFuture.get(5, TimeUnit.SECONDS);
                String proto = conn.getTlsProtocol();
                conn.close();
                if (!pingReply.ok()) {
                    return TestResult.fail(pingReply.message() != null ? pingReply.message() : "PING failed");
                }
                return TestResult.ok(proto != null ? "Connected (" + proto + ")" : "Connected (plain TCP)");
            } catch (Exception e) {
                conn.close();
                String msg = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
                if (!useTls && (earlyDisconnect.get() != null || "Not connected to server".equals(msg))) {
                    return TestResult.fail("Server requires TLS or closed connection. Turn on 'Use TLS' in Settings.");
                }
                return TestResult.fail(msg != null ? msg : "Connection test failed");
            }
        }
    }

    public AuthResult authenticate(
            String host,
            int port,
            String username,
            String password,
            boolean registerMode,
            Consumer<String> onPostLoginLine,
            Consumer<String> onPostLoginDisconnect) {
        return authenticate(host, port, false, null, username, password, registerMode,
                onPostLoginLine, onPostLoginDisconnect);
    }

    public AuthResult authenticate(
            String host,
            int port,
            boolean useTls,
            String username,
            String password,
            boolean registerMode,
            Consumer<String> onPostLoginLine,
            Consumer<String> onPostLoginDisconnect) {
        return authenticate(host, port, useTls, null, username, password, registerMode,
                onPostLoginLine, onPostLoginDisconnect);
    }

    /**
     * Connects to {@code host:port} (optionally over TLS with a custom trusted certificate),
     * sends HELLO (protocol=2), and executes REGISTER/LOGIN.
     * MUST be called from a background thread.
     */
    public AuthResult authenticate(
            String host,
            int port,
            boolean useTls,
            String trustedCertPath,
            String username,
            String password,
            boolean registerMode,
            Consumer<String> onPostLoginLine,
            Consumer<String> onPostLoginDisconnect) {

        Objects.requireNonNull(username, "username must not be null");
        Objects.requireNonNull(password, "password must not be null");

        String validationError = validateCredentials(username, password, registerMode);
        if (validationError != null) {
            return AuthResult.fail(validationError);
        }

        try (RequestTracker authTracker = new RequestTracker(10_000L)) {
            AtomicBoolean handoffComplete = new AtomicBoolean(false);
            java.util.concurrent.atomic.AtomicReference<String> earlyDisconnectReason = new java.util.concurrent.atomic.AtomicReference<>();

            ClientConnection connection = new ClientConnection(
                    line -> {
                        if (handoffComplete.get()) {
                            if (onPostLoginLine != null) {
                                onPostLoginLine.accept(line);
                            }
                            return;
                        }
                        try {
                            ServerMessage msg = ServerMessageParser.parse(line);
                            if (msg instanceof ServerMessage.Reply reply) {
                                authTracker.complete(reply);
                            }
                        } catch (IllegalArgumentException ignored) {
                        }
                    },
                    reason -> {
                        if (!handoffComplete.get()) {
                            earlyDisconnectReason.compareAndSet(null, reason);
                            authTracker.failAll("Disconnected from server: " + reason);
                        } else if (onPostLoginDisconnect != null) {
                            onPostLoginDisconnect.accept(reason);
                        }
                    }
            );

            try {
                connection.connect(host, port, useTls, trustedCertPath);
            } catch (IOException e) {
                String msg = e.getMessage();
                if (msg != null && (msg.contains("TLS") || msg.contains("Certificate") || msg.contains("Connection refused"))) {
                    return AuthResult.fail(msg);
                }
                return AuthResult.fail("Cannot reach server at " + host + ":" + port + ". Make sure the server is running.");
            }

            try {
                // 1. Handshake
                String helloId = authTracker.nextId();
                CompletableFuture<ServerMessage.Reply> helloFuture = authTracker.register(helloId);
                connection.send(ServerMessageParser.buildHello(helloId, "javafx"));
                if (earlyDisconnectReason.get() != null) {
                    connection.close();
                    return AuthResult.fail(!useTls
                            ? "Connection closed before handshake. If the server requires TLS, turn on 'Use TLS' in Settings."
                            : "Disconnected from server: " + earlyDisconnectReason.get());
                }
                ServerMessage.Reply helloReply;
                try {
                    helloReply = helloFuture.get(10, TimeUnit.SECONDS);
                } catch (Exception helloEx) {
                    connection.close();
                    String causeMsg = helloEx.getCause() != null ? helloEx.getCause().getMessage() : helloEx.getMessage();
                    if (!useTls && causeMsg != null && causeMsg.toLowerCase().contains("disconnected")) {
                        return AuthResult.fail("Connection closed before handshake. If the server requires TLS, turn on 'Use TLS' in Settings.");
                    }
                    return AuthResult.fail(causeMsg != null ? causeMsg : "Handshake failed");
                }
                if (!helloReply.ok() || helloReply.protocol() == null || helloReply.protocol() != ServerMessageParser.PROTOCOL_VERSION) {
                    connection.close();
                    return AuthResult.fail(helloReply.message() != null ? helloReply.message() : "Unsupported protocol");
                }

                // 2. Register if requested
                if (registerMode) {
                    String regId = authTracker.nextId();
                    CompletableFuture<ServerMessage.Reply> regFuture = authTracker.register(regId);
                    connection.send(ServerMessageParser.buildAuth(regId, "REGISTER", username, password));
                    ServerMessage.Reply regReply = regFuture.get(10, TimeUnit.SECONDS);
                    if (!regReply.ok()) {
                        connection.close();
                        return AuthResult.fail(regReply.message() != null ? regReply.message() : "Registration failed");
                    }
                }

                // 3. Login
                String loginId = authTracker.nextId();
                CompletableFuture<ServerMessage.Reply> loginFuture = authTracker.register(loginId);
                handoffComplete.set(false);
                connection.send(ServerMessageParser.buildAuth(loginId, "LOGIN", username, password));
                ServerMessage.Reply loginReply = loginFuture.get(10, TimeUnit.SECONDS);
                if (!loginReply.ok()) {
                    connection.close();
                    return AuthResult.fail(loginReply.message() != null ? loginReply.message() : "Authentication failed");
                }

                handoffComplete.set(true);
                return AuthResult.ok(
                        loginReply.username() != null ? loginReply.username() : username,
                        loginReply.token(),
                        connection
                );
            } catch (Exception e) {
                connection.close();
                String msg = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
                if (!useTls && (earlyDisconnectReason.get() != null
                        || "Not connected to server".equals(msg))) {
                    return AuthResult.fail("Connection closed before handshake. If the server requires TLS, turn on 'Use TLS' in Settings.");
                }
                return AuthResult.fail(msg != null ? msg : "Authentication failed");
            }
        }
    }

    /**
     * Resumes an existing session over a new TCP/TLS connection using an in-memory session token.
     */
    public AuthResult resume(
            String host,
            int port,
            boolean useTls,
            String trustedCertPath,
            String token,
            Consumer<String> onPostLoginLine,
            Consumer<String> onPostLoginDisconnect) {
        if (token == null || token.isBlank()) {
            return AuthResult.fail("INVALID_TOKEN", "Your session expired, please log in again.");
        }

        try (RequestTracker authTracker = new RequestTracker(10_000L)) {
            AtomicBoolean handoffComplete = new AtomicBoolean(false);
            java.util.concurrent.atomic.AtomicReference<String> earlyDisconnectReason = new java.util.concurrent.atomic.AtomicReference<>();

            ClientConnection connection = new ClientConnection(
                    line -> {
                        if (handoffComplete.get()) {
                            if (onPostLoginLine != null) {
                                onPostLoginLine.accept(line);
                            }
                            return;
                        }
                        try {
                            ServerMessage msg = ServerMessageParser.parse(line);
                            if (msg instanceof ServerMessage.Reply reply) {
                                authTracker.complete(reply);
                            }
                        } catch (IllegalArgumentException ignored) {
                        }
                    },
                    reason -> {
                        if (!handoffComplete.get()) {
                            earlyDisconnectReason.compareAndSet(null, reason);
                            authTracker.failAll("Disconnected from server: " + reason);
                        } else if (onPostLoginDisconnect != null) {
                            onPostLoginDisconnect.accept(reason);
                        }
                    }
            );

            try {
                connection.connect(host, port, useTls, trustedCertPath);
            } catch (IOException e) {
                String msg = e.getMessage();
                if (msg != null && (msg.contains("TLS") || msg.contains("Certificate") || msg.contains("Connection refused"))) {
                    return AuthResult.fail(msg);
                }
                return AuthResult.fail("Cannot reach server at " + host + ":" + port + ". Make sure the server is running.");
            }

            try {
                String helloId = authTracker.nextId();
                CompletableFuture<ServerMessage.Reply> helloFuture = authTracker.register(helloId);
                connection.send(ServerMessageParser.buildHello(helloId, "javafx"));
                ServerMessage.Reply helloReply = helloFuture.get(10, TimeUnit.SECONDS);
                if (!helloReply.ok() || helloReply.protocol() == null || helloReply.protocol() != ServerMessageParser.PROTOCOL_VERSION) {
                    connection.close();
                    return AuthResult.fail(helloReply.message() != null ? helloReply.message() : "Unsupported protocol");
                }

                String resumeId = authTracker.nextId();
                CompletableFuture<ServerMessage.Reply> resumeFuture = authTracker.register(resumeId);
                connection.send(ServerMessageParser.buildResume(resumeId, token));
                ServerMessage.Reply resumeReply = resumeFuture.get(10, TimeUnit.SECONDS);
                if (!resumeReply.ok()) {
                    connection.close();
                    return AuthResult.fail(resumeReply.error(), resumeReply.message() != null
                            ? resumeReply.message()
                            : "Your session expired, please log in again.");
                }

                handoffComplete.set(true);
                return AuthResult.ok(resumeReply.username(), token, connection);
            } catch (Exception e) {
                connection.close();
                String msg = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
                if (!useTls && (earlyDisconnectReason.get() != null || "Not connected to server".equals(msg))) {
                    return AuthResult.fail("Connection closed before handshake. If the server requires TLS, turn on 'Use TLS' in Settings.");
                }
                return AuthResult.fail(msg != null ? msg : "Session resume failed");
            }
        }
    }
}
