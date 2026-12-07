package com.surya.chat.network;

import com.surya.chat.model.Message;
import com.surya.chat.model.User;
import com.surya.chat.protocol.Commands;
import com.surya.chat.protocol.ProtocolException;
import com.surya.chat.protocol.ProtocolParser;
import com.surya.chat.protocol.ProtocolParser.ParsedCommand;
import com.surya.chat.service.AuthService;
import com.surya.chat.service.GroupService;
import com.surya.chat.service.MessageService;
import com.surya.chat.service.PresenceService;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Handles a single client TCP connection on its own worker thread.
 */
public class ClientHandler implements Runnable {

    private static final Logger LOGGER = Logger.getLogger(ClientHandler.class.getName());

    private final Socket socket;
    private final SessionRegistry sessionRegistry;
    private final AuthService authService;
    private final MessageService messageService;
    private final GroupService groupService;
    private final PresenceService presenceService;

    private PrintWriter out;
    private volatile User authenticatedUser;

    public ClientHandler(
            Socket socket,
            SessionRegistry sessionRegistry,
            AuthService authService,
            MessageService messageService,
            GroupService groupService,
            PresenceService presenceService) {
        this.socket = socket;
        this.sessionRegistry = sessionRegistry;
        this.authService = authService;
        this.messageService = messageService;
        this.groupService = groupService;
        this.presenceService = presenceService;
    }

    public String getUsername() {
        User user = authenticatedUser;
        return user != null ? user.getUsername() : null;
    }

    /**
     * Thread-safe write to this client's socket.
     */
    public synchronized void send(String message) {
        if (out != null) {
            out.println(message);
        }
    }

    public void close() {
        try {
            if (!socket.isClosed()) {
                socket.close();
            }
        } catch (IOException ignored) {
        }
    }

    @Override
    public void run() {
        String remoteAddress = String.valueOf(socket.getRemoteSocketAddress());
        LOGGER.info("Client connected: " + remoteAddress);

        try (BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter writer = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)) {
            this.out = writer;

            String line;
            while ((line = in.readLine()) != null) {
                if (!handleLine(line)) {
                    break;
                }
            }
        } catch (IOException e) {
            LOGGER.log(Level.INFO, "Connection closed for " + (getUsername() != null ? getUsername() : remoteAddress)
                    + ": " + e.getMessage());
        } finally {
            cleanup();
        }
    }

    private boolean handleLine(String line) {
        ParsedCommand cmd;
        try {
            cmd = ProtocolParser.parse(line);
        } catch (ProtocolException e) {
            sendError(e.getMessage());
            return true;
        }

        try {
            if (Commands.LOGOUT.equals(cmd.command())) {
                sendOk("Goodbye");
                return false;
            }

            if (authenticatedUser == null) {
                return handleUnauthenticated(cmd);
            }
            return handleAuthenticated(cmd);
        } catch (IllegalArgumentException e) {
            sendError(e.getMessage());
        } catch (SQLException e) {
            LOGGER.log(Level.SEVERE, "Database error handling command " + cmd.command(), e);
            sendError("Internal server error");
        }
        return true;
    }

    private boolean handleUnauthenticated(ParsedCommand cmd) throws SQLException {
        switch (cmd.command()) {
            case Commands.REGISTER -> {
                String username = cmd.args()[0];
                String password = cmd.args()[1];
                authService.register(username, password);
                LOGGER.info("User registered: " + username);
                sendOk("Registered " + username);
            }
            case Commands.LOGIN -> {
                String username = cmd.args()[0];
                String password = cmd.args()[1];
                User user;
                try {
                    user = authService.authenticate(username, password);
                } catch (IllegalArgumentException e) {
                    sendError(e.getMessage());
                    return false;
                }
                if (!sessionRegistry.register(user.getUsername(), this)) {
                    LOGGER.warning("Rejected duplicate login for: " + username);
                    sendError("User already logged in");
                    return false;
                }
                this.authenticatedUser = user;
                LOGGER.info("User logged in: " + username);
                sendOk("Logged in as " + username);
                presenceService.broadcastOnline(username);
                messageService.deliverUndeliveredMessages(user, this);
            }
            default -> sendError("Login required");
        }
        return true;
    }

    private boolean handleAuthenticated(ParsedCommand cmd) throws SQLException {
        switch (cmd.command()) {
            case Commands.REGISTER, Commands.LOGIN -> sendError("Already logged in as " + authenticatedUser.getUsername());
            case Commands.MSG -> {
                messageService.sendDirectMessage(authenticatedUser, cmd.args()[0], cmd.args()[1]);
                sendOk("Message sent");
            }
            case Commands.GROUP_CREATE -> {
                groupService.createGroup(authenticatedUser, cmd.args()[0]);
                sendOk("Group created: " + cmd.args()[0]);
            }
            case Commands.GROUP_JOIN -> {
                groupService.joinGroup(authenticatedUser, cmd.args()[0]);
                sendOk("Joined group: " + cmd.args()[0]);
            }
            case Commands.GROUP_LEAVE -> {
                groupService.leaveGroup(authenticatedUser, cmd.args()[0]);
                sendOk("Left group: " + cmd.args()[0]);
            }
            case Commands.GROUP_MSG -> {
                groupService.sendGroupMessage(authenticatedUser, cmd.args()[0], cmd.args()[1]);
                sendOk("Group message sent");
            }
            case Commands.HISTORY -> {
                String target = cmd.args()[0];
                int limit = Integer.parseInt(cmd.args()[1]);
                List<Message> history = messageService.getHistory(authenticatedUser, target, limit);
                for (Message msg : history) {
                    send(MessageService.formatHistoryEntry(msg));
                }
                sendOk("History complete (" + history.size() + ")");
            }
            case Commands.USERS -> send(presenceService.buildOnlineUsersResponse());
            case Commands.ALL_USERS -> send(presenceService.buildAllUsersResponse(authenticatedUser.getId()));
            case Commands.GROUPS -> send(groupService.buildUserGroupsResponse(authenticatedUser));
            default -> sendError("Unsupported command: " + cmd.command());
        }
        return true;
    }

    private void sendOk(String message) {
        send(Commands.OK + Commands.DELIMITER + message);
    }

    private void sendError(String reason) {
        send(Commands.ERROR + Commands.DELIMITER + reason);
    }

    private void cleanup() {
        User user = authenticatedUser;
        if (user != null) {
            boolean removed = sessionRegistry.unregister(user.getUsername(), this);
            if (removed) {
                presenceService.broadcastOffline(user.getUsername());
                LOGGER.info("User disconnected: " + user.getUsername());
            }
        }
        close();
    }
}
