package com.surya.chat.network;

import com.surya.chat.model.User;
import com.surya.chat.protocol.Commands;
import com.surya.chat.protocol.ErrorCodes;
import com.surya.chat.protocol.JsonCodec;
import com.surya.chat.protocol.ProtocolException;
import com.surya.chat.protocol.ProtocolParser;
import com.surya.chat.protocol.ProtocolParser.ParsedCommand;
import com.surya.chat.protocol.Validator;
import com.surya.chat.service.PresenceService;
import com.surya.chat.util.Config;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Handles a single client connection on its own worker thread using Protocol v2 JSON lines
 * over {@link ChatConnection}.
 */
public class ClientHandler implements Runnable {

    private static final Logger LOGGER = Logger.getLogger(ClientHandler.class.getName());

    private final ChatConnection connection;
    private final SessionRegistry sessionRegistry;
    private final CommandRouter commandRouter;
    private final PresenceService presenceService;
    private final Validator validator;
    private final RateLimiter.MessageBucket messageBucket;
    private final RateLimiter.MessageBucket receiptBucket;
    private final ConnectionLimiter connectionLimiter;
    private final int idleTimeoutMs;
    private final int maxPreAuthMalformedLines;
    private final String remoteHostAddress;

    private volatile boolean handshaken;
    private volatile User authenticatedUser;
    private volatile String sessionTokenHash;
    private volatile String clientLabel;
    private int preAuthMalformedCount;

    public ClientHandler(
            ChatConnection connection,
            SessionRegistry sessionRegistry,
            CommandRouter commandRouter,
            PresenceService presenceService,
            Validator validator,
            RateLimiter rateLimiter,
            ConnectionLimiter connectionLimiter,
            Config config) {
        this.connection = connection;
        this.sessionRegistry = sessionRegistry;
        this.commandRouter = commandRouter;
        this.presenceService = presenceService;
        this.validator = validator;
        this.messageBucket = rateLimiter.newMessageBucket();
        this.receiptBucket = rateLimiter.newReceiptBucket();
        this.connectionLimiter = connectionLimiter;
        this.idleTimeoutMs = Math.max(1, config.getIdleTimeoutSeconds()) * 1000;
        this.maxPreAuthMalformedLines = Math.max(1, config.getMaxPreAuthMalformedLines());
        this.remoteHostAddress = connection.remoteAddress();
    }

    public String getRemoteHostAddress() {
        return remoteHostAddress;
    }

    public boolean isSecure() {
        return connection.isSecure();
    }

    public boolean isHandshaken() {
        return handshaken;
    }

    public void markHandshaken() throws IOException {
        this.handshaken = true;
        this.connection.setReadTimeout(idleTimeoutMs);
    }

    public User getAuthenticatedUser() {
        return authenticatedUser;
    }

    public void setAuthenticatedUser(User user) {
        this.authenticatedUser = user;
    }

    public String getSessionTokenHash() {
        return sessionTokenHash;
    }

    public void setSessionTokenHash(String sessionTokenHash) {
        this.sessionTokenHash = sessionTokenHash;
    }

    public String getClientLabel() {
        return clientLabel;
    }

    public void setClientLabel(String clientLabel) {
        this.clientLabel = clientLabel;
    }

    public String getUsername() {
        User user = authenticatedUser;
        return user != null ? user.getUsername() : null;
    }

    public RateLimiter.MessageDecision tryConsumeMessageToken() {
        return messageBucket.tryConsume();
    }

    public RateLimiter.MessageDecision tryConsumeReceiptToken() {
        return receiptBucket.tryConsume();
    }

    public void send(String message) {
        connection.send(message);
    }

    public void close() {
        connection.close();
    }

    @Override
    public void run() {
        LOGGER.info("Client connected (" + (connection.isSecure() ? "TLS" : "plain") + "): " + remoteHostAddress);

        try {
            connection.setReadTimeout(Commands.HANDSHAKE_TIMEOUT_MS);
            if (connection.isSecure()) {
                try {
                    connection.startHandshake();
                } catch (SocketTimeoutException e) {
                    LOGGER.warning("TLS handshake timeout from " + remoteHostAddress);
                    return;
                } catch (SSLException e) {
                    LOGGER.warning("TLS handshake failed from " + remoteHostAddress + ": " + e.getMessage());
                    return;
                }
            }

            try {
                String line;
                while ((line = connection.readLine()) != null) {
                    if (!handleLine(line)) {
                        break;
                    }
                }
            } catch (SocketTimeoutException e) {
                if (!handshaken) {
                    LOGGER.info("Handshake timeout for " + remoteHostAddress);
                    send(JsonCodec.error(null, ErrorCodes.UNSUPPORTED_PROTOCOL, "Handshake timeout"));
                } else {
                    LOGGER.info("Idle timeout for " + (getUsername() != null ? getUsername() : remoteHostAddress));
                    send(JsonCodec.eventIdleTimeout());
                }
            }
        } catch (IOException e) {
            LOGGER.log(Level.INFO, "Connection closed for " + (getUsername() != null ? getUsername() : remoteHostAddress)
                    + ": " + e.getMessage());
        } catch (RuntimeException e) {
            LOGGER.log(Level.SEVERE, "Unexpected error handling client " + remoteHostAddress, e);
        } finally {
            cleanup();
        }
    }

    private boolean handleLine(String line) {
        ParsedCommand cmd;
        try {
            cmd = ProtocolParser.parse(line, validator);
        } catch (ProtocolException e) {
            boolean tooLong = ErrorCodes.TOO_LONG.equals(e.getErrorCode());
            String code = (!handshaken && !tooLong) ? ErrorCodes.UNSUPPORTED_PROTOCOL : e.getErrorCode();
            send(JsonCodec.error(e.getRequestId(), code, e.getMessage()));
            if (!handshaken || tooLong) {
                return false;
            }
            if (authenticatedUser == null) {
                preAuthMalformedCount++;
                if (preAuthMalformedCount >= maxPreAuthMalformedLines) {
                    LOGGER.warning("Closing connection from " + remoteHostAddress
                            + " after " + preAuthMalformedCount + " malformed pre-auth lines");
                    return false;
                }
            }
            return true;
        }
        return commandRouter.route(this, cmd);
    }

    private void cleanup() {
        User user = authenticatedUser;
        boolean wasAuthenticated = user != null;
        if (wasAuthenticated) {
            commandRouter.onConnectionClosed(this, user);
            boolean removed = sessionRegistry.unregister(user.getUsername(), this);
            if (removed) {
                presenceService.recordLastSeenNow(user);
                presenceService.broadcastOffline(user.getUsername());
                LOGGER.info("User disconnected: " + user.getUsername());
            }
        }
        connectionLimiter.release(remoteHostAddress, wasAuthenticated);
        close();
    }
}
