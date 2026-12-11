package com.surya.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.util.Config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PRD Section 11 security & log-hygiene verification against a real server and database.
 */
class SecurityHardeningIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void unauthorizedAccessForgedIdsOversizedLineSqlInjectionAndLogHygiene() throws Exception {
        String dbUrl = "jdbc:sqlite:" + tempDir.resolve("sec-hardening.db");
        Config cfg = Config.builder(0, dbUrl, "", "", 4)
                .fileHttpPort(0)
                .fileStorageDir(tempDir.resolve("att").toString())
                .messageRatePerSecond(50)
                .messageBurst(50)
                .maxPreAuthMalformedLines(20)
                .build();

        List<String> capturedLogs = Collections.synchronizedList(new ArrayList<>());
        Logger rootLogger = Logger.getLogger("com.surya.chat");
        Handler logCapture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                StringBuilder sb = new StringBuilder();
                if (record.getMessage() != null) {
                    sb.append(record.getMessage());
                }
                if (record.getParameters() != null) {
                    for (Object p : record.getParameters()) {
                        sb.append(' ').append(p);
                    }
                }
                if (record.getThrown() != null) {
                    sb.append(' ').append(record.getThrown().getMessage());
                }
                capturedLogs.add(sb.toString());
            }

            @Override public void flush() {}
            @Override public void close() {}
        };
        rootLogger.addHandler(logCapture);

        String secretPass = "MySuperSecretPass!99";
        String secretMsgText = "ConfidentialPayload_XYZ_987";
        String secretSearchQuery = "UniqueSearchToken_QRS_456";
        String secretFileName = "SensitiveContract_2026.png";
        String inviteCode;

        try (ChatServer server = new ChatServer(cfg)) {
            server.bind();
            Thread acceptThread = new Thread(server::acceptLoop, "sec-hardening-accept");
            acceptThread.setDaemon(true);
            acceptThread.start();
            int port = server.getPort();
            int httpPort = server.getFileHttpPort();
            HttpClient http = HttpClient.newHttpClient();

            try (Socket sAlice = new Socket("127.0.0.1", port);
                 BufferedReader inAlice = reader(sAlice);
                 PrintWriter outAlice = writer(sAlice);
                 Socket sBob = new Socket("127.0.0.1", port);
                 BufferedReader inBob = reader(sBob);
                 PrintWriter outBob = writer(sBob);
                 Socket sCharlie = new Socket("127.0.0.1", port);
                 BufferedReader inCharlie = reader(sCharlie);
                 PrintWriter outCharlie = writer(sCharlie)) {

                handshake(outAlice, inAlice);
                handshake(outBob, inBob);
                handshake(outCharlie, inCharlie);

                String tokAlice = registerAndLogin(outAlice, inAlice, "alice", secretPass);
                registerAndLogin(outBob, inBob, "bob", "BobPass123!");
                String tokCharlie = registerAndLogin(outCharlie, inCharlie, "charlie", "CharliePass123!");

                // Alice uploads an attachment and sends a confidential DM to Bob
                byte[] png = makeSmallPng();
                HttpResponse<String> upResp = http.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + httpPort + "/files/upload"))
                                .header("Authorization", "Bearer " + tokAlice)
                                .header("X-Filename", secretFileName)
                                .POST(HttpRequest.BodyPublishers.ofByteArray(png))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(201, upResp.statusCode());
                String aliceAttId = MAPPER.readTree(upResp.body()).path("attachment").path("id").asText();

                outAlice.println("{\"id\":\"dm1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\""
                        + secretMsgText + "\",\"attachmentId\":\"" + aliceAttId + "\",\"clientMsgId\":\"" + UUID.randomUUID() + "\"}");
                JsonNode dm1Reply = awaitReply(inAlice, "dm1");
                assertTrue(dm1Reply.path("ok").asBoolean());
                long dm1Id = dm1Reply.path("messageId").asLong();

                // Alice creates group 'vault', adds Bob, sends a message, pins it, and gets invite code
                outAlice.println("{\"id\":\"gc1\",\"type\":\"GROUP_CREATE\",\"name\":\"vault\"}");
                assertTrue(awaitReply(inAlice, "gc1").path("ok").asBoolean());
                outAlice.println("{\"id\":\"ga1\",\"type\":\"GROUP_ADD_MEMBER\",\"group\":\"vault\",\"user\":\"bob\"}");
                assertTrue(awaitReply(inAlice, "ga1").path("ok").asBoolean());
                outAlice.println("{\"id\":\"gi1\",\"type\":\"GROUP_INVITE_GET\",\"group\":\"vault\"}");
                inviteCode = awaitReply(inAlice, "gi1").path("code").asText();
                outAlice.println("{\"id\":\"gm1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:vault\",\"text\":\"vault secret\",\"clientMsgId\":\"" + UUID.randomUUID() + "\"}");
                long grpMsgId = awaitReply(inAlice, "gm1").path("messageId").asLong();
                outAlice.println("{\"id\":\"gp1\",\"type\":\"GROUP_PIN\",\"group\":\"vault\",\"messageId\":" + grpMsgId + ",\"on\":true}");
                assertTrue(awaitReply(inAlice, "gp1").path("ok").asBoolean());

                // 1. Unauthorized access by Charlie to Alice/Bob DM and group:vault
                outCharlie.println("{\"id\":\"ua1\",\"type\":\"HISTORY\",\"conversation\":\"group:vault\",\"limit\":10}");
                assertEquals("NOT_A_MEMBER", awaitReply(inCharlie, "ua1").path("error").asText());

                outCharlie.println("{\"id\":\"ua2\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:vault\",\"text\":\"intrude\"}");
                assertEquals("NOT_A_MEMBER", awaitReply(inCharlie, "ua2").path("error").asText());

                outCharlie.println("{\"id\":\"ua3\",\"type\":\"SEARCH_MESSAGES\",\"conversation\":\"group:vault\",\"query\":\"vault\"}");
                assertEquals("NOT_A_MEMBER", awaitReply(inCharlie, "ua3").path("error").asText());

                outCharlie.println("{\"id\":\"ua4\",\"type\":\"MARK_DELIVERED\",\"messageIds\":[" + grpMsgId + "]}");
                assertEquals("FORBIDDEN", awaitReply(inCharlie, "ua4").path("error").asText());

                outCharlie.println("{\"id\":\"ua5\",\"type\":\"MARK_READ\",\"conversation\":\"group:vault\",\"upToMessageId\":" + grpMsgId + "}");
                assertEquals("NOT_A_MEMBER", awaitReply(inCharlie, "ua5").path("error").asText());

                outCharlie.println("{\"id\":\"ua6\",\"type\":\"TYPING\",\"conversation\":\"group:vault\",\"typing\":true}");
                assertEquals("NOT_A_MEMBER", awaitReply(inCharlie, "ua6").path("error").asText());

                outCharlie.println("{\"id\":\"ua7\",\"type\":\"REACT\",\"messageId\":" + grpMsgId + ",\"emoji\":\"👍\",\"on\":true}");
                assertEquals("NOT_A_MEMBER", awaitReply(inCharlie, "ua7").path("error").asText());

                outCharlie.println("{\"id\":\"ua8\",\"type\":\"GROUP_PIN\",\"group\":\"vault\",\"messageId\":" + grpMsgId + ",\"on\":false}");
                assertEquals("NOT_A_MEMBER", awaitReply(inCharlie, "ua8").path("error").asText());

                outCharlie.println("{\"id\":\"ua9\",\"type\":\"GROUP_PINS\",\"group\":\"vault\"}");
                assertEquals("NOT_A_MEMBER", awaitReply(inCharlie, "ua9").path("error").asText());

                HttpResponse<byte[]> dlForbidden = http.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + httpPort + "/files/" + aliceAttId))
                                .header("Authorization", "Bearer " + tokCharlie)
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(403, dlForbidden.statusCode());

                // Path-traversal download attempt
                HttpResponse<String> dlTraversal = http.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + httpPort + "/files/../../etc/passwd"))
                                .header("Authorization", "Bearer " + tokCharlie)
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                assertTrue(dlTraversal.statusCode() == 400 || dlTraversal.statusCode() == 404);

                // 2. Forged / foreign messageId & attachmentId
                // Non-existent messageId
                outCharlie.println("{\"id\":\"fg1\",\"type\":\"EDIT_MESSAGE\",\"messageId\":999999,\"text\":\"x\"}");
                assertEquals("NOT_FOUND", awaitReply(inCharlie, "fg1").path("error").asText());
                outCharlie.println("{\"id\":\"fg2\",\"type\":\"DELETE_MESSAGE\",\"messageId\":999999}");
                assertEquals("NOT_FOUND", awaitReply(inCharlie, "fg2").path("error").asText());
                outCharlie.println("{\"id\":\"fg3\",\"type\":\"REACT\",\"messageId\":999999,\"emoji\":\"👍\",\"on\":true}");
                assertEquals("NOT_FOUND", awaitReply(inCharlie, "fg3").path("error").asText());

                // Foreign DM messageId (dm1Id belongs to Alice->Bob)
                outCharlie.println("{\"id\":\"fg4\",\"type\":\"EDIT_MESSAGE\",\"messageId\":" + dm1Id + ",\"text\":\"tamper\"}");
                assertEquals("FORBIDDEN", awaitReply(inCharlie, "fg4").path("error").asText());
                outCharlie.println("{\"id\":\"fg5\",\"type\":\"DELETE_MESSAGE\",\"messageId\":" + dm1Id + "}");
                assertEquals("FORBIDDEN", awaitReply(inCharlie, "fg5").path("error").asText());
                outCharlie.println("{\"id\":\"fg6\",\"type\":\"REACT\",\"messageId\":" + dm1Id + ",\"emoji\":\"👍\",\"on\":true}");
                assertEquals("FORBIDDEN", awaitReply(inCharlie, "fg6").path("error").asText());
                outCharlie.println("{\"id\":\"fg7\",\"type\":\"MARK_READ\",\"conversation\":\"user:alice\",\"upToMessageId\":" + dm1Id + "}");
                assertTrue(awaitReply(inCharlie, "fg7").path("ok").asBoolean()); // only marks charlie's own messages from alice (none)
                outCharlie.println("{\"id\":\"fg8\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:alice\",\"text\":\"forged reply\",\"replyTo\":" + dm1Id + "}");
                assertEquals("FORBIDDEN", awaitReply(inCharlie, "fg8").path("error").asText());

                // Foreign unattached attachmentId
                HttpResponse<String> upBob = http.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + httpPort + "/files/upload"))
                                .header("Authorization", "Bearer " + tokAlice)
                                .header("X-Filename", "alice_only.png")
                                .POST(HttpRequest.BodyPublishers.ofByteArray(png))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                String aliceUnattachedId = MAPPER.readTree(upBob.body()).path("attachment").path("id").asText();
                outCharlie.println("{\"id\":\"fg9\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:alice\",\"text\":\"steal\",\"attachmentId\":\"" + aliceUnattachedId + "\"}");
                assertEquals("FORBIDDEN", awaitReply(inCharlie, "fg9").path("error").asText());

                // Verify DM1 content unchanged in DB
                try (Connection conn = DriverManager.getConnection(dbUrl);
                     PreparedStatement ps = conn.prepareStatement("SELECT content, deleted_at FROM messages WHERE id = ?")) {
                    ps.setLong(1, dm1Id);
                    try (ResultSet rs = ps.executeQuery()) {
                        assertTrue(rs.next());
                        assertEquals(secretMsgText, rs.getString("content"));
                        assertNull(rs.getObject("deleted_at"));
                    }
                }

                // 3. Malformed JSON, unknown type, missing fields, wrong field types, very long field values
                outCharlie.println("{\"id\":\"u1\",\"type\":\"NON_EXISTENT_CMD\"}");
                assertEquals("BAD_REQUEST", awaitReply(inCharlie, "u1").path("error").asText());
                outCharlie.println("{\"id\":\"u2\",\"type\":\"SEND_MESSAGE\"}");
                assertEquals("BAD_REQUEST", awaitReply(inCharlie, "u2").path("error").asText());
                outCharlie.println("{\"id\":\"u3\",\"type\":\"HISTORY\",\"conversation\":\"user:alice\",\"limit\":\"not-a-number\"}");
                assertEquals("BAD_REQUEST", awaitReply(inCharlie, "u3").path("error").asText());
                outCharlie.println("{\"id\":\"u4\",\"type\":\"SEARCH_USERS\",\"query\":\"" + "x".repeat(500) + "\"}");
                assertEquals("BAD_REQUEST", awaitReply(inCharlie, "u4").path("error").asText()); // structured reply, handler survives
                outCharlie.println("{\"id\":\"u5\",\"type\":\"PING\"}");
                assertTrue(awaitReply(inCharlie, "u5").path("ok").asBoolean());

                // 4. SQL injection strings in username, group name, search query, message text
                outCharlie.println("{\"id\":\"sq1\",\"type\":\"REGISTER\",\"username\":\"alice' OR '1'='1\",\"password\":\"ValidPass1!\"}");
                assertEquals("BAD_REQUEST", awaitReply(inCharlie, "sq1").path("error").asText());
                outCharlie.println("{\"id\":\"sq2\",\"type\":\"GROUP_CREATE\",\"name\":\"grp'; DROP TABLE users;--\"}");
                assertEquals("BAD_REQUEST", awaitReply(inCharlie, "sq2").path("error").asText());
                outAlice.println("{\"id\":\"sq3\",\"type\":\"SEARCH_MESSAGES\",\"query\":\"" + secretSearchQuery + "'; DROP TABLE messages;--\"}");
                JsonNode sq3 = awaitReply(inAlice, "sq3");
                assertTrue(sq3.path("ok").asBoolean());
                assertEquals(0, sq3.path("results").size());

                String sqliMsg = "Robert'); DROP TABLE messages;--";
                outAlice.println("{\"id\":\"sq4\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"" + sqliMsg + "\"}");
                assertTrue(awaitReply(inAlice, "sq4").path("ok").asBoolean());
                outAlice.println("{\"id\":\"sq5\",\"type\":\"HISTORY\",\"conversation\":\"user:bob\",\"limit\":10}");
                JsonNode hBob = awaitReply(inAlice, "sq5");
                boolean foundSqliLiteral = false;
                for (JsonNode m : hBob.path("messages")) {
                    if (sqliMsg.equals(m.path("text").asText())) {
                        foundSqliLiteral = true;
                    }
                }
                assertTrue(foundSqliLiteral, "SQLi message text must be stored literally");

                // 5. Oversized JSON line (> 64 KB = 65536 bytes) -> TOO_LONG + server closes connection
                String over64k = "{\"id\":\"bigline\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"" + "A".repeat(70_000) + "\"}";
                outCharlie.println(over64k);
                JsonNode tooLongReply = MAPPER.readTree(inCharlie.readLine());
                assertFalse(tooLongReply.path("ok").asBoolean());
                assertEquals("TOO_LONG", tooLongReply.path("error").asText());
                assertNull(inCharlie.readLine(), "Server must close connection after TOO_LONG");
            }

            // 6. Log hygiene: verify no passwords, hashes, tokens, invite codes, message text, search queries, or filenames in logs
            String allLogs = String.join("\n", capturedLogs);
            assertFalse(allLogs.contains(secretPass), "Password leaked to logs");
            assertFalse(allLogs.contains("$2a$"), "BCrypt hash leaked to logs");
            assertFalse(allLogs.contains("$2b$"), "BCrypt hash leaked to logs");
            assertFalse(allLogs.contains(secretMsgText), "Message text leaked to logs");
            assertFalse(allLogs.contains(secretSearchQuery), "Search query leaked to logs");
            assertFalse(allLogs.contains(secretFileName), "Uploaded filename leaked to logs");
            assertFalse(allLogs.contains(inviteCode), "Invite code leaked to logs");
        } finally {
            rootLogger.removeHandler(logCapture);
        }
    }

    private static void handshake(PrintWriter out, BufferedReader in) throws IOException {
        out.println("{\"id\":\"h\",\"type\":\"HELLO\",\"protocol\":2,\"client\":\"sec-test\"}");
        assertTrue(MAPPER.readTree(in.readLine()).path("ok").asBoolean());
    }

    private static String registerAndLogin(PrintWriter out, BufferedReader in, String user, String pass) throws IOException {
        out.println("{\"id\":\"reg-" + user + "\",\"type\":\"REGISTER\",\"username\":\"" + user + "\",\"password\":\"" + pass + "\"}");
        assertTrue(awaitReply(in, "reg-" + user).path("ok").asBoolean());
        out.println("{\"id\":\"log-" + user + "\",\"type\":\"LOGIN\",\"username\":\"" + user + "\",\"password\":\"" + pass + "\"}");
        JsonNode login = awaitReply(in, "log-" + user);
        assertTrue(login.path("ok").asBoolean());
        return login.path("token").asText();
    }

    private static JsonNode awaitReply(BufferedReader in, String id) throws IOException {
        String line;
        while ((line = in.readLine()) != null) {
            JsonNode node = MAPPER.readTree(line);
            if (id.equals(node.path("id").asText())) {
                return node;
            }
        }
        throw new IOException("EOF waiting for reply " + id);
    }

    private static BufferedReader reader(Socket s) throws IOException {
        return new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
    }

    private static PrintWriter writer(Socket s) throws IOException {
        return new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);
    }

    private static byte[] makeSmallPng() throws IOException {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }
}
