package com.surya.chat;

import com.surya.chat.dao.GroupDao;
import com.surya.chat.dao.MessageDao;
import com.surya.chat.dao.UserDao;
import com.surya.chat.db.Database;
import com.surya.chat.network.ClientHandler;
import com.surya.chat.network.SessionRegistry;
import com.surya.chat.service.AuthService;
import com.surya.chat.service.GroupService;
import com.surya.chat.service.MessageService;
import com.surya.chat.service.PresenceService;
import com.surya.chat.util.Config;

import java.io.IOException;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.sql.SQLException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.Logger;

/**
 * TCP chat server entry point. Accepts incoming client sockets on the main loop
 * and dispatches each connection to a cached thread pool.
 */
public class ChatServer implements AutoCloseable {

    private static final Logger LOGGER = Logger.getLogger(ChatServer.class.getName());

    private final Config config;
    private final Database database;
    private final SessionRegistry sessionRegistry;
    private final AuthService authService;
    private final MessageService messageService;
    private final GroupService groupService;
    private final PresenceService presenceService;
    private final ExecutorService executor;

    private volatile boolean running;
    private ServerSocket serverSocket;

    public ChatServer(Config config) throws SQLException {
        this.config = config;
        this.database = new Database(config);
        if (database.isSqlite()) {
            database.initializeSqliteSchema();
        }

        UserDao userDao = new UserDao(database);
        MessageDao messageDao = new MessageDao(database);
        GroupDao groupDao = new GroupDao(database);

        this.sessionRegistry = new SessionRegistry();
        this.authService = new AuthService(userDao);
        this.messageService = new MessageService(userDao, groupDao, messageDao, sessionRegistry);
        this.groupService = new GroupService(groupDao, messageDao, sessionRegistry);
        this.presenceService = new PresenceService(sessionRegistry, userDao);
        this.executor = Executors.newCachedThreadPool();
    }

    public int getPort() {
        return serverSocket != null ? serverSocket.getLocalPort() : config.getServerPort();
    }

    public SessionRegistry getSessionRegistry() {
        return sessionRegistry;
    }

    /**
     * Binds the server socket and blocks on the accept loop until stopped.
     */
    public void start() throws IOException {
        bind();
        acceptLoop();
    }

    /**
     * Binds the server socket without blocking; useful for tests that run {@link #acceptLoop()} asynchronously.
     */
    public void bind() throws IOException {
        this.serverSocket = new ServerSocket(config.getServerPort());
        this.running = true;
        LOGGER.info("ChatServer listening on port " + getPort());
    }

    public void acceptLoop() {
        while (running) {
            try {
                Socket clientSocket = serverSocket.accept();
                ClientHandler handler = new ClientHandler(
                        clientSocket,
                        sessionRegistry,
                        authService,
                        messageService,
                        groupService,
                        presenceService
                );
                executor.submit(handler);
            } catch (IOException e) {
                if (running) {
                    LOGGER.log(Level.WARNING, "Error accepting client connection", e);
                }
            }
        }
    }

    @Override
    public void close() {
        running = false;
        if (serverSocket != null && !serverSocket.isClosed()) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
        for (ClientHandler handler : sessionRegistry.getAllHandlers()) {
            handler.close();
        }
        executor.shutdownNow();
        database.close();
        LOGGER.info("ChatServer stopped");
    }

    private static void configureLogging() {
        try (InputStream in = ChatServer.class.getResourceAsStream("/logging.properties")) {
            if (in != null) {
                LogManager.getLogManager().readConfiguration(in);
            }
        } catch (IOException ignored) {
        }
    }

    public static void main(String[] args) {
        configureLogging();
        try {
            Config config = Config.load();
            try (ChatServer server = new ChatServer(config)) {
                Runtime.getRuntime().addShutdownHook(new Thread(server::close));
                server.start();
            }
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Fatal error starting ChatServer", e);
            System.exit(1);
        }
    }
}
