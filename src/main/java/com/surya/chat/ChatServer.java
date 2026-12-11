package com.surya.chat;

import com.surya.chat.dao.AttachmentDao;
import com.surya.chat.dao.BlockDao;
import com.surya.chat.dao.ConversationSettingsDao;
import com.surya.chat.dao.GroupDao;
import com.surya.chat.dao.MessageDao;
import com.surya.chat.dao.MessageStatusDao;
import com.surya.chat.dao.ReactionDao;
import com.surya.chat.dao.SessionDao;
import com.surya.chat.dao.UserDao;
import com.surya.chat.db.Database;
import com.surya.chat.network.ChatConnection;
import com.surya.chat.network.ClientHandler;
import com.surya.chat.network.CommandRouter;
import com.surya.chat.network.ConnectionLimiter;
import com.surya.chat.network.FileHttpServer;
import com.surya.chat.network.RateLimiter;
import com.surya.chat.network.SessionRegistry;
import com.surya.chat.network.TcpChatConnection;
import com.surya.chat.protocol.JsonCodec;
import com.surya.chat.protocol.Validator;
import com.surya.chat.service.AccountService;
import com.surya.chat.service.AttachmentService;
import com.surya.chat.service.AuthService;
import com.surya.chat.service.BlockService;
import com.surya.chat.service.GroupService;
import com.surya.chat.service.MessageService;
import com.surya.chat.service.PresenceService;
import com.surya.chat.service.SessionService;
import com.surya.chat.service.TypingService;
import com.surya.chat.util.Config;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.sql.SQLException;
import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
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
    private final Validator validator;
    private final RateLimiter rateLimiter;
    private final ConnectionLimiter connectionLimiter;
    private final CommandRouter commandRouter;
    private final PresenceService presenceService;
    private final SessionService sessionService;
    private final TypingService typingService;
    private final AttachmentService attachmentService;
    private final ExecutorService executor;
    private final ScheduledExecutorService sessionCleanupScheduler;

    private volatile boolean running;
    private ServerSocket plainServerSocket;
    private ServerSocket tlsServerSocket;
    private FileHttpServer fileHttpServer;
    private SSLContext tlsSslContext;

    public ChatServer(Config config) throws SQLException {
        this(config, Clock.systemUTC());
    }

    public ChatServer(Config config, Clock clock) throws SQLException {
        this.config = config;
        this.database = new Database(config);
        this.database.migrate();

        UserDao userDao = new UserDao(database);
        MessageDao messageDao = new MessageDao(database);
        GroupDao groupDao = new GroupDao(database);
        SessionDao sessionDao = new SessionDao(database);
        MessageStatusDao messageStatusDao = new MessageStatusDao(database);
        ReactionDao reactionDao = new ReactionDao(database);
        AttachmentDao attachmentDao = new AttachmentDao(database);
        BlockDao blockDao = new BlockDao(database);
        ConversationSettingsDao conversationSettingsDao = new ConversationSettingsDao(database);

        this.sessionRegistry = new SessionRegistry();
        this.validator = new Validator(config);
        this.rateLimiter = new RateLimiter(config, clock, true);
        this.connectionLimiter = new ConnectionLimiter(config);

        AuthService authService = new AuthService(userDao);
        MessageService messageService = new MessageService(
                userDao, groupDao, messageDao, messageStatusDao, reactionDao, sessionRegistry);
        GroupService groupService = new GroupService(groupDao, messageDao, userDao, sessionRegistry);
        try {
            this.attachmentService = new AttachmentService(attachmentDao, groupDao, rateLimiter, config, clock);
        } catch (IOException e) {
            throw new SQLException("Failed to initialize attachment storage", e);
        }
        messageService.setAttachmentSupport(attachmentDao, attachmentService);
        messageService.setPeopleSearchSupport(blockDao, conversationSettingsDao);
        groupService.setAttachmentSupport(attachmentDao, attachmentService);
        groupService.setPeopleSearchSupport(blockDao, conversationSettingsDao);
        this.attachmentService.setProfileSupport(userDao, blockDao);
        this.presenceService = new PresenceService(sessionRegistry, userDao);
        this.presenceService.setBlockDao(blockDao);
        this.sessionService = new SessionService(sessionDao, userDao, config, clock);
        this.typingService = new TypingService(userDao, groupDao, sessionRegistry, clock);
        this.typingService.setBlockDao(blockDao);
        BlockService blockService = new BlockService(blockDao, userDao);
        AccountService accountService = new AccountService(
                userDao, blockDao, sessionDao, conversationSettingsDao, groupDao, attachmentDao, sessionRegistry, rateLimiter);
        this.commandRouter = new CommandRouter(
                sessionRegistry, authService, messageService, groupService,
                presenceService, sessionService, userDao, typingService, rateLimiter, connectionLimiter);
        this.commandRouter.setPeopleSearchSupport(accountService, blockService);
        this.executor = Executors.newCachedThreadPool();
        this.sessionCleanupScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "session-cleanup");
            t.setDaemon(true);
            return t;
        });
        this.sessionCleanupScheduler.scheduleAtFixedRate(() -> {
            try {
                sessionService.cleanupExpiredSessions();
            } catch (SQLException e) {
                LOGGER.log(Level.WARNING, "Failed to clean up expired sessions", e);
            }
            attachmentService.cleanupOrphans();
        }, 5, 5, TimeUnit.MINUTES);
    }

    public int getFileHttpPort() {
        return fileHttpServer != null ? fileHttpServer.getPort() : config.getFileHttpPort();
    }

    public AttachmentService getAttachmentService() {
        return attachmentService;
    }

    public int getPort() {
        if (plainServerSocket != null) {
            return plainServerSocket.getLocalPort();
        }
        if (tlsServerSocket != null) {
            return tlsServerSocket.getLocalPort();
        }
        return config.getServerPort();
    }

    public int getTlsPort() {
        return tlsServerSocket != null ? tlsServerSocket.getLocalPort() : config.getTlsPort();
    }

    public SessionRegistry getSessionRegistry() {
        return sessionRegistry;
    }

    public Database getDatabase() {
        return database;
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
        if (config.isTlsRequired() && !config.isTlsEnabled()) {
            throw new IllegalStateException("server.tls.required=true requires server.tls.enabled=true");
        }
        if (!config.isTlsRequired()) {
            this.plainServerSocket = new ServerSocket();
            this.plainServerSocket.setReuseAddress(true);
            this.plainServerSocket.bind(new java.net.InetSocketAddress(config.getServerPort()));
            LOGGER.info("ChatServer listening (plain TCP) on " + plainServerSocket.getLocalSocketAddress());
        }
        if (config.isTlsEnabled()) {
            this.tlsSslContext = createSslContext();
            this.tlsServerSocket = createTlsServerSocket(this.tlsSslContext);
            this.tlsServerSocket.setReuseAddress(true);
            this.tlsServerSocket.bind(new java.net.InetSocketAddress(config.getTlsPort()));
            LOGGER.info("ChatServer listening (TLS " + String.join(",", config.getTlsProtocols())
                    + ") on " + tlsServerSocket.getLocalSocketAddress());
        }
        this.fileHttpServer = new FileHttpServer(config, this.tlsSslContext, sessionService, attachmentService);
        this.fileHttpServer.start();
        this.running = true;
    }

    private SSLContext createSslContext() throws IOException {
        String ksPath = config.getTlsKeystorePath();
        if (ksPath == null || ksPath.isBlank()) {
            throw new IllegalStateException("server.tls.keystore must be set when server.tls.enabled=true");
        }
        char[] ksPass = config.getTlsKeystorePassword().toCharArray();
        try {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(Path.of(ksPath))) {
                ks.load(in, ksPass);
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, ksPass);
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(kmf.getKeyManagers(), null, null);
            return sslContext;
        } catch (Exception e) {
            throw new IOException("Failed to initialize TLS context", e);
        }
    }

    private ServerSocket createTlsServerSocket(SSLContext sslContext) throws IOException {
        try {
            SSLServerSocket sslSocket = (SSLServerSocket) sslContext.getServerSocketFactory().createServerSocket();
            sslSocket.setEnabledProtocols(config.getTlsProtocols());
            return sslSocket;
        } catch (Exception e) {
            throw new IOException("Failed to initialize TLS server socket", e);
        }
    }

    public void acceptLoop() {
        if (plainServerSocket != null && tlsServerSocket != null) {
            Thread tlsThread = new Thread(() -> acceptLoopOn(tlsServerSocket, "TLS"), "chat-tls-accept");
            tlsThread.setDaemon(true);
            tlsThread.start();
            acceptLoopOn(plainServerSocket, "plain TCP");
        } else if (tlsServerSocket != null) {
            acceptLoopOn(tlsServerSocket, "TLS");
        } else if (plainServerSocket != null) {
            acceptLoopOn(plainServerSocket, "plain TCP");
        }
    }

    private void acceptLoopOn(ServerSocket listener, String label) {
        while (running) {
            try {
                Socket clientSocket = listener.accept();
                String remoteHost = clientSocket.getInetAddress() != null
                        ? clientSocket.getInetAddress().getHostAddress()
                        : "unknown";
                if (!connectionLimiter.tryAcquire(remoteHost)) {
                    LOGGER.warning("Connection limit exceeded (" + label + ") from " + remoteHost);
                    if (!(clientSocket instanceof javax.net.ssl.SSLSocket)) {
                        try (PrintWriter w = new PrintWriter(new OutputStreamWriter(clientSocket.getOutputStream(), StandardCharsets.UTF_8), true)) {
                            w.println(JsonCodec.rateLimited(null, 5, "Too many connections from your address"));
                        } catch (IOException ignored) {
                        }
                    }
                    try {
                        clientSocket.close();
                    } catch (IOException ignored) {
                    }
                    continue;
                }
                ChatConnection chatConn = new TcpChatConnection(clientSocket, config.getOutgoingQueueCapacity());
                ClientHandler handler = new ClientHandler(
                        chatConn,
                        sessionRegistry,
                        commandRouter,
                        presenceService,
                        validator,
                        rateLimiter,
                        connectionLimiter,
                        config
                );
                executor.submit(handler);
            } catch (IOException e) {
                if (running) {
                    LOGGER.log(Level.WARNING, "Error accepting " + label + " client connection", e);
                }
            }
        }
    }

    @Override
    public void close() {
        running = false;
        closeSocketQuietly(plainServerSocket);
        closeSocketQuietly(tlsServerSocket);
        if (fileHttpServer != null) {
            fileHttpServer.close();
        }
        for (ClientHandler handler : sessionRegistry.getAllHandlers()) {
            handler.close();
        }
        executor.shutdownNow();
        try {
            executor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        sessionCleanupScheduler.shutdownNow();
        rateLimiter.close();
        typingService.close();
        database.close();
        LOGGER.info("ChatServer stopped");
    }

    private static void closeSocketQuietly(ServerSocket s) {
        if (s != null && !s.isClosed()) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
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
