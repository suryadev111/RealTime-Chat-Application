package com.surya.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.util.Config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecurityIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    private static final class MutableClock extends Clock {
        private final AtomicLong millis = new AtomicLong(1_000_000L);

        void advanceSeconds(long seconds) {
            millis.addAndGet(seconds * 1000L);
        }

        @Override
        public ZoneId getZone() { return ZoneId.of("UTC"); }

        @Override
        public Clock withZone(ZoneId zone) { return this; }

        @Override
        public Instant instant() { return Instant.ofEpochMilli(millis.get()); }
    }

    @Test
    void loginLockoutMessageFloodOversizedNonMemberAndPing() throws Exception {
        MutableClock clock = new MutableClock();
        Config cfg = Config.builder(0, "jdbc:sqlite:" + tempDir.resolve("sec1.db"), "", "", 1)
                .loginAddressMaxFailures(5)
                .loginLockoutSeconds(60)
                .messageRatePerSecond(2)
                .messageBurst(3)
                .build();

        try (ChatServer server = new ChatServer(cfg, clock)) {
            server.bind();
            new Thread(server::acceptLoop, "sec1-accept").start();
            int port = server.getPort();

            try (Socket s = new Socket("127.0.0.1", port);
                 BufferedReader in = reader(s);
                 PrintWriter out = writer(s)) {
                handshake(out, in);

                // PING works after HELLO
                out.println("{\"id\":\"p1\",\"type\":\"PING\"}");
                JsonNode pingReply = MAPPER.readTree(in.readLine());
                assertTrue(pingReply.path("ok").asBoolean());

                // Register alice & bob
                out.println("{\"id\":\"r1\",\"type\":\"REGISTER\",\"username\":\"alice\",\"password\":\"pass1234\"}");
                assertTrue(MAPPER.readTree(in.readLine()).path("ok").asBoolean());
                out.println("{\"id\":\"r2\",\"type\":\"REGISTER\",\"username\":\"bob\",\"password\":\"pass1234\"}");
                assertTrue(MAPPER.readTree(in.readLine()).path("ok").asBoolean());

                // 5 wrong passwords -> 5th triggers RATE_LIMITED lockout
                for (int i = 1; i <= 4; i++) {
                    out.println("{\"id\":\"w" + i + "\",\"type\":\"LOGIN\",\"username\":\"alice\",\"password\":\"wrongpass\"}");
                    JsonNode r = MAPPER.readTree(in.readLine());
                    assertFalse(r.path("ok").asBoolean());
                    assertEquals("INVALID_CREDENTIALS", r.path("error").asText());
                }
                out.println("{\"id\":\"w5\",\"type\":\"LOGIN\",\"username\":\"alice\",\"password\":\"wrongpass\"}");
                JsonNode lockReply = MAPPER.readTree(in.readLine());
                assertFalse(lockReply.path("ok").asBoolean());
                assertEquals("RATE_LIMITED", lockReply.path("error").asText());
                assertTrue(lockReply.path("retryAfterSeconds").asLong() > 0);

                // Correct password is also refused during lockout
                out.println("{\"id\":\"okDuringLock\",\"type\":\"LOGIN\",\"username\":\"alice\",\"password\":\"pass1234\"}");
                JsonNode refused = MAPPER.readTree(in.readLine());
                assertFalse(refused.path("ok").asBoolean());
                assertEquals("RATE_LIMITED", refused.path("error").asText());

                // Advance clock past lockout -> login succeeds
                clock.advanceSeconds(61);
                out.println("{\"id\":\"okAfter\",\"type\":\"LOGIN\",\"username\":\"alice\",\"password\":\"pass1234\"}");
                assertTrue(MAPPER.readTree(in.readLine()).path("ok").asBoolean());

                // Oversized message (> 4000 chars) rejected and nothing stored
                String tooLongText = "a".repeat(4001);
                out.println("{\"id\":\"big1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\""
                        + tooLongText + "\",\"clientMsgId\":\"" + UUID.randomUUID() + "\"}");
                JsonNode bigReply = MAPPER.readTree(in.readLine());
                assertFalse(bigReply.path("ok").asBoolean());
                assertEquals("BAD_REQUEST", bigReply.path("error").asText());

                out.println("{\"id\":\"h0\",\"type\":\"HISTORY\",\"conversation\":\"user:bob\",\"limit\":50}");
                JsonNode h0 = MAPPER.readTree(in.readLine());
                assertEquals(0, h0.path("messages").size());

                // Message flood: burst 3 allowed, 4th gets RATE_LIMITED, connection stays open
                for (int i = 1; i <= 3; i++) {
                    out.println("{\"id\":\"m" + i + "\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"hi " + i + "\",\"clientMsgId\":\"" + UUID.randomUUID() + "\"}");
                    assertTrue(MAPPER.readTree(in.readLine()).path("ok").asBoolean());
                }
                out.println("{\"id\":\"m4\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"hi 4\",\"clientMsgId\":\"" + UUID.randomUUID() + "\"}");
                JsonNode floodReply = MAPPER.readTree(in.readLine());
                assertFalse(floodReply.path("ok").asBoolean());
                assertEquals("RATE_LIMITED", floodReply.path("error").asText());
                assertTrue(floodReply.path("retryAfterSeconds").asLong() >= 1);

                // Connection still alive for other commands
                out.println("{\"id\":\"gc1\",\"type\":\"GROUP_CREATE\",\"name\":\"secret-grp\"}");
                assertTrue(MAPPER.readTree(in.readLine()).path("ok").asBoolean());
            }

            // Bob logs in and cannot send or read history of secret-grp (NOT_A_MEMBER)
            try (Socket s2 = new Socket("127.0.0.1", port);
                 BufferedReader in2 = reader(s2);
                 PrintWriter out2 = writer(s2)) {
                handshake(out2, in2);
                out2.println("{\"id\":\"lb\",\"type\":\"LOGIN\",\"username\":\"bob\",\"password\":\"pass1234\"}");
                assertTrue(MAPPER.readTree(in2.readLine()).path("ok").asBoolean());
                // Drain offline messages from alice (3)
                for (int i = 0; i < 3; i++) {
                    MAPPER.readTree(in2.readLine());
                }

                out2.println("{\"id\":\"nm1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:secret-grp\",\"text\":\"sneak\",\"clientMsgId\":\"" + UUID.randomUUID() + "\"}");
                JsonNode nmSend = MAPPER.readTree(in2.readLine());
                assertFalse(nmSend.path("ok").asBoolean());
                assertEquals("NOT_A_MEMBER", nmSend.path("error").asText());

                out2.println("{\"id\":\"nm2\",\"type\":\"HISTORY\",\"conversation\":\"group:secret-grp\",\"limit\":10}");
                JsonNode nmHist = MAPPER.readTree(in2.readLine());
                assertFalse(nmHist.path("ok").asBoolean());
                assertEquals("NOT_A_MEMBER", nmHist.path("error").asText());
            }
        }
    }

    @Test
    void extraConnectionsRefusedAndIdleConnectionsClosed() throws Exception {
        Config cfg = Config.builder(0, "jdbc:sqlite:" + tempDir.resolve("sec2.db"), "", "", 1)
                .maxConnectionsPerAddress(2)
                .maxUnauthenticatedPerAddress(2)
                .idleTimeoutSeconds(1)
                .build();

        try (ChatServer server = new ChatServer(cfg)) {
            server.bind();
            new Thread(server::acceptLoop, "sec2-accept").start();
            int port = server.getPort();

            List<Socket> held = new ArrayList<>();
            try {
                Socket s1 = new Socket("127.0.0.1", port);
                held.add(s1);
                BufferedReader in1 = reader(s1);
                PrintWriter out1 = writer(s1);
                handshake(out1, in1);

                Socket s2 = new Socket("127.0.0.1", port);
                held.add(s2);
                BufferedReader in2 = reader(s2);
                PrintWriter out2 = writer(s2);
                handshake(out2, in2);

                // 3rd connection exceeds maxConnectionsPerAddress=2 -> RATE_LIMITED + closed
                try (Socket s3 = new Socket("127.0.0.1", port);
                     BufferedReader in3 = reader(s3)) {
                    JsonNode err = MAPPER.readTree(in3.readLine());
                    assertFalse(err.path("ok").asBoolean());
                    assertEquals("RATE_LIMITED", err.path("error").asText());
                    assertNull(in3.readLine());
                }

                // Idle connection s1 closes after ~1s with IDLE_TIMEOUT event
                JsonNode idleEvt = MAPPER.readTree(in1.readLine());
                assertEquals("IDLE_TIMEOUT", idleEvt.path("event").asText());
                assertNull(in1.readLine());
            } finally {
                for (Socket s : held) {
                    try { s.close(); } catch (IOException ignored) {}
                }
            }
        }
    }

    @Test
    void badRequestRepliesEchoIdAndSpecificMessage() throws Exception {
        Config cfg = Config.builder(0, "jdbc:sqlite:" + tempDir.resolve("badreq.db"), "", "", 1)
                .maxPreAuthMalformedLines(20)
                .build();

        try (ChatServer server = new ChatServer(cfg)) {
            server.bind();
            new Thread(server::acceptLoop, "badreq-accept").start();
            int port = server.getPort();

            try (Socket s = new Socket("127.0.0.1", port);
                 BufferedReader in = reader(s);
                 PrintWriter out = writer(s)) {
                handshake(out, in);

                // Invalid JSON -> no id
                out.println("{not-json");
                JsonNode badJson = MAPPER.readTree(in.readLine());
                assertFalse(badJson.path("ok").asBoolean());
                assertEquals("BAD_REQUEST", badJson.path("error").asText());
                assertEquals("Invalid JSON", badJson.path("message").asText());
                assertTrue(badJson.path("id").isMissingNode());

                // Short password on REGISTER -> echoes id + specific message
                out.println("{\"id\":\"req-pw\",\"type\":\"REGISTER\",\"username\":\"alice\",\"password\":\"short\"}");
                JsonNode pwErr = MAPPER.readTree(in.readLine());
                assertEquals("req-pw", pwErr.path("id").asText());
                assertFalse(pwErr.path("ok").asBoolean());
                assertEquals("BAD_REQUEST", pwErr.path("error").asText());
                assertEquals("Password must be 8 to 72 characters", pwErr.path("message").asText());

                // Invalid username on REGISTER -> echoes id + specific message
                out.println("{\"id\":\"req-user\",\"type\":\"REGISTER\",\"username\":\"a\",\"password\":\"pass1234\"}");
                JsonNode userErr = MAPPER.readTree(in.readLine());
                assertEquals("req-user", userErr.path("id").asText());
                assertEquals("BAD_REQUEST", userErr.path("error").asText());
                assertEquals("Username must be 3 to 30 characters using letters, digits, dot, dash or underscore",
                        userErr.path("message").asText());

                // Strict field type check -> echoes id + specific message
                out.println("{\"id\":\"req-type\",\"type\":\"REGISTER\",\"username\":12345,\"password\":\"pass1234\"}");
                JsonNode typeErr = MAPPER.readTree(in.readLine());
                assertEquals("req-type", typeErr.path("id").asText());
                assertEquals("BAD_REQUEST", typeErr.path("error").asText());
                assertEquals("Field 'username' must be a string", typeErr.path("message").asText());

                // Register valid user and test post-auth BAD_REQUEST cases
                out.println("{\"id\":\"req-ok\",\"type\":\"REGISTER\",\"username\":\"alice\",\"password\":\"pass1234\"}");
                assertTrue(MAPPER.readTree(in.readLine()).path("ok").asBoolean());
                out.println("{\"id\":\"req-login\",\"type\":\"LOGIN\",\"username\":\"alice\",\"password\":\"pass1234\"}");
                assertTrue(MAPPER.readTree(in.readLine()).path("ok").asBoolean());

                out.println("{\"id\":\"req-msg\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:alice\",\"text\":\"   \"}");
                JsonNode msgErr = MAPPER.readTree(in.readLine());
                assertEquals("req-msg", msgErr.path("id").asText());
                assertEquals("BAD_REQUEST", msgErr.path("error").asText());
                assertTrue(msgErr.path("message").asText().contains("blank"));

                out.println("{\"id\":\"req-hist\",\"type\":\"HISTORY\",\"conversation\":\"user:alice\",\"limit\":999}");
                JsonNode histErr = MAPPER.readTree(in.readLine());
                assertEquals("req-hist", histErr.path("id").asText());
                assertEquals("BAD_REQUEST", histErr.path("error").asText());
                assertTrue(histErr.path("message").asText().contains("200"));

                out.println("{\"id\":\"req-grp\",\"type\":\"GROUP_CREATE\",\"name\":\"x\"}");
                JsonNode grpErr = MAPPER.readTree(in.readLine());
                assertEquals("req-grp", grpErr.path("id").asText());
                assertEquals("BAD_REQUEST", grpErr.path("error").asText());
                assertTrue(grpErr.path("message").asText().contains("Group name"));
            }
        }
    }

    private static void handshake(PrintWriter out, BufferedReader in) throws IOException {
        out.println("{\"id\":\"h\",\"type\":\"HELLO\",\"protocol\":2,\"client\":\"test\"}");
        JsonNode reply = MAPPER.readTree(in.readLine());
        assertTrue(reply.path("ok").asBoolean());
    }

    private static BufferedReader reader(Socket socket) throws IOException {
        return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    }

    private static PrintWriter writer(Socket socket) throws IOException {
        return new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
    }
}
