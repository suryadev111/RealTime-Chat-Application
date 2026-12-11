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
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void resumeReplacesStaleConnectionLogoutRevokesRateLimitsFailuresAndLogsNoSecrets() throws Exception {
        List<String> capturedLogs = new ArrayList<>();
        Logger rootLogger = Logger.getLogger("com.surya.chat");
        Handler logCapture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getMessage() != null) {
                    capturedLogs.add(record.getMessage());
                }
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        rootLogger.addHandler(logCapture);

        Config cfg = Config.builder(0, "jdbc:sqlite:" + tempDir.resolve("sess-int.db"), "", "", 1).build();
        try (ChatServer server = new ChatServer(cfg)) {
            server.bind();
            new Thread(server::acceptLoop, "sess-int-accept").start();
            int port = server.getPort();

            String aliceToken;
            String secretPassword = "SuperSecretPassword99!";

            // 1. Alice registers & logs in, receives token, and stays connected (simulating stale socket)
            Socket s1 = new Socket("127.0.0.1", port);
            BufferedReader in1 = reader(s1);
            PrintWriter out1 = writer(s1);
            handshake(out1, in1);

            out1.println("{\"id\":\"r1\",\"type\":\"REGISTER\",\"username\":\"alice\",\"password\":\"" + secretPassword + "\"}");
            assertTrue(MAPPER.readTree(in1.readLine()).path("ok").asBoolean());
            out1.println("{\"id\":\"l1\",\"type\":\"LOGIN\",\"username\":\"alice\",\"password\":\"" + secretPassword + "\"}");
            JsonNode loginReply = MAPPER.readTree(in1.readLine());
            assertTrue(loginReply.path("ok").asBoolean());
            aliceToken = loginReply.path("token").asText();
            assertFalse(aliceToken.isBlank());
            assertFalse(loginReply.path("expiresAt").asText().isBlank());

            // 2. Observer bob logs in to watch for any offline blip when alice resumes
            try (Socket sBob = new Socket("127.0.0.1", port);
                 BufferedReader inBob = reader(sBob);
                 PrintWriter outBob = writer(sBob)) {
                handshake(outBob, inBob);
                outBob.println("{\"id\":\"rb\",\"type\":\"REGISTER\",\"username\":\"bob\",\"password\":\"pass1234\"}");
                assertTrue(MAPPER.readTree(inBob.readLine()).path("ok").asBoolean());
                outBob.println("{\"id\":\"lb\",\"type\":\"LOGIN\",\"username\":\"bob\",\"password\":\"pass1234\"}");
                assertTrue(MAPPER.readTree(inBob.readLine()).path("ok").asBoolean());
                // Drain bob's online STATUS event on alice's socket s1
                assertEquals("STATUS", MAPPER.readTree(in1.readLine()).path("event").asText());

                // 3. Alice resumes on a new socket while s1 is still open -> replaces s1 without offline blip
                try (Socket s2 = new Socket("127.0.0.1", port);
                     BufferedReader in2 = reader(s2);
                     PrintWriter out2 = writer(s2)) {
                    handshake(out2, in2);
                    out2.println("{\"id\":\"res1\",\"type\":\"RESUME\",\"token\":\"" + aliceToken + "\"}");
                    JsonNode resumeReply = MAPPER.readTree(in2.readLine());
                    assertTrue(resumeReply.path("ok").asBoolean());
                    assertEquals("alice", resumeReply.path("username").asText());

                    // Old socket s1 is closed cleanly by server
                    assertNull(in1.readLine());

                    // Bob should NOT receive an OFFLINE status for alice
                    outBob.println("{\"id\":\"u1\",\"type\":\"USERS\"}");
                    JsonNode usersReply = MAPPER.readTree(inBob.readLine());
                    assertTrue(usersReply.path("ok").asBoolean());

                    // 4. Logout revokes token
                    out2.println("{\"id\":\"lo\",\"type\":\"LOGOUT\"}");
                    assertTrue(MAPPER.readTree(in2.readLine()).path("ok").asBoolean());
                }
            } finally {
                s1.close();
            }

            // 5. Revoked token fails with INVALID_TOKEN, and 5 failures trigger RATE_LIMITED lockout
            try (Socket s3 = new Socket("127.0.0.1", port);
                 BufferedReader in3 = reader(s3);
                 PrintWriter out3 = writer(s3)) {
                handshake(out3, in3);
                for (int i = 1; i <= 4; i++) {
                    out3.println("{\"id\":\"bad" + i + "\",\"type\":\"RESUME\",\"token\":\"" + aliceToken + "\"}");
                    JsonNode err = MAPPER.readTree(in3.readLine());
                    assertFalse(err.path("ok").asBoolean());
                    assertEquals("INVALID_TOKEN", err.path("error").asText());
                }
                out3.println("{\"id\":\"bad5\",\"type\":\"RESUME\",\"token\":\"" + aliceToken + "\"}");
                JsonNode lock = MAPPER.readTree(in3.readLine());
                assertFalse(lock.path("ok").asBoolean());
                assertEquals("RATE_LIMITED", lock.path("error").asText());
                assertTrue(lock.path("retryAfterSeconds").asLong() > 0);
            }

            // 6. Verify no password or token appears in captured logs
            for (String logLine : capturedLogs) {
                assertFalse(logLine.contains(secretPassword), "Password leaked to logs");
                assertFalse(logLine.contains(aliceToken), "Token leaked to logs");
            }
        } finally {
            rootLogger.removeHandler(logCapture);
        }
    }

    private static void handshake(PrintWriter out, BufferedReader in) throws IOException {
        out.println("{\"id\":\"h\",\"type\":\"HELLO\",\"protocol\":2,\"client\":\"test\"}");
        assertTrue(MAPPER.readTree(in.readLine()).path("ok").asBoolean());
    }

    private static BufferedReader reader(Socket socket) throws IOException {
        return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    }

    private static PrintWriter writer(Socket socket) throws IOException {
        return new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
    }
}
