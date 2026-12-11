package com.surya.chat.network;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.dao.GroupDao;
import com.surya.chat.dao.MessageDao;
import com.surya.chat.dao.SessionDao;
import com.surya.chat.dao.UserDao;
import com.surya.chat.db.Database;
import com.surya.chat.protocol.Validator;
import com.surya.chat.service.AuthService;
import com.surya.chat.service.GroupService;
import com.surya.chat.service.MessageService;
import com.surya.chat.service.PresenceService;
import com.surya.chat.service.SessionService;
import com.surya.chat.util.Config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientHandlerAndConnectionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    private static final class FakeChatConnection implements ChatConnection {
        private final Deque<String> incoming = new ArrayDeque<>();
        private final List<String> outgoing = new ArrayList<>();
        private boolean closed;

        FakeChatConnection(String... lines) {
            incoming.addAll(List.of(lines));
        }

        @Override
        public String readLine() {
            return incoming.pollFirst();
        }

        @Override
        public void send(String line) {
            outgoing.add(line);
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public String remoteAddress() {
            return "10.0.0.42";
        }

        @Override
        public boolean isSecure() {
            return true;
        }
    }

    @Test
    void processesCommandsOverFakeChatConnectionWithoutSockets() throws Exception {
        Config cfg = Config.builder(0, "jdbc:sqlite:" + tempDir.resolve("fakeconn.db"), "", "", 1).build();
        try (Database db = new Database(cfg);
             RateLimiter rateLimiter = new RateLimiter(cfg)) {
            db.migrate();
            UserDao userDao = new UserDao(db);
            MessageDao messageDao = new MessageDao(db);
            GroupDao groupDao = new GroupDao(db);
            SessionDao sessionDao = new SessionDao(db);

            SessionRegistry registry = new SessionRegistry();
            AuthService auth = new AuthService(userDao);
            MessageService msgSvc = new MessageService(userDao, groupDao, messageDao, registry);
            GroupService grpSvc = new GroupService(groupDao, messageDao, registry);
            PresenceService presSvc = new PresenceService(registry, userDao);
            SessionService sessSvc = new SessionService(sessionDao, userDao, cfg);
            ConnectionLimiter connLimiter = new ConnectionLimiter(cfg);
            CommandRouter router = new CommandRouter(registry, auth, msgSvc, grpSvc, presSvc, sessSvc, rateLimiter, connLimiter);

            FakeChatConnection fake = new FakeChatConnection(
                    "{\"id\":\"1\",\"type\":\"HELLO\",\"protocol\":2,\"client\":\"fake\"}",
                    "{\"id\":\"2\",\"type\":\"PING\"}",
                    "{\"id\":\"3\",\"type\":\"REGISTER\",\"username\":\"alice\",\"password\":\"pass1234\"}",
                    "{\"id\":\"4\",\"type\":\"LOGIN\",\"username\":\"alice\",\"password\":\"pass1234\"}",
                    "{\"id\":\"5\",\"type\":\"LOGOUT\"}"
            );

            ClientHandler handler = new ClientHandler(fake, registry, router, presSvc, new Validator(cfg), rateLimiter, connLimiter, cfg);
            handler.run();

            assertTrue(fake.closed);
            assertEquals(5, fake.outgoing.size());
            assertTrue(MAPPER.readTree(fake.outgoing.get(0)).path("ok").asBoolean());
            assertTrue(MAPPER.readTree(fake.outgoing.get(1)).path("ok").asBoolean());
            JsonNode regReply = MAPPER.readTree(fake.outgoing.get(2));
            assertFalse(regReply.path("token").asText().isBlank());
            JsonNode loginReply = MAPPER.readTree(fake.outgoing.get(3));
            assertFalse(loginReply.path("token").asText().isBlank());
            assertTrue(MAPPER.readTree(fake.outgoing.get(4)).path("ok").asBoolean());
        }
    }

    @Test
    void boundedOutgoingQueueClosesSlowConsumerWithoutBlocking() throws Exception {
        try (ServerSocket server = new ServerSocket(0);
             Socket client = new Socket("127.0.0.1", server.getLocalPort());
             Socket serverSide = server.accept()) {
            TcpChatConnection conn = new TcpChatConnection(serverSide, 4);

            // Never read from 'client' and flood outgoing queue with large payloads
            String payload = "x".repeat(4096);
            long startMs = System.currentTimeMillis();
            for (int i = 0; i < 200; i++) {
                conn.send(payload);
            }
            long elapsedMs = System.currentTimeMillis() - startMs;
            assertTrue(elapsedMs < 5000, "send() should never block on slow consumer, took " + elapsedMs + "ms");
            conn.close();
        }
    }
}
