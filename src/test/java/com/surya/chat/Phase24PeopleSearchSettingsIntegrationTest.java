package com.surya.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.util.Config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Phase24PeopleSearchSettingsIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir(cleanup = CleanupMode.NEVER)
    Path tempDir;

    @Test
    void blockingPresenceTypingReceiptsAndGroupAddChecks() throws Exception {
        String dbUrl = "jdbc:sqlite:" + tempDir.resolve("p24_block.db");
        Config cfg = Config.builder(0, dbUrl, "", "", 30)
                .messageRatePerSecond(50)
                .messageBurst(50)
                .build();

        try (ChatServer server = new ChatServer(cfg)) {
            server.bind();
            new Thread(server::acceptLoop, "p24-block-accept").start();
            int port = server.getPort();

            try (Socket sAlice = new Socket("127.0.0.1", port);
                 BufferedReader inAlice = reader(sAlice);
                 PrintWriter outAlice = writer(sAlice);
                 Socket sBob = new Socket("127.0.0.1", port);
                 BufferedReader inBob = reader(sBob);
                 PrintWriter outBob = writer(sBob)) {

                helloAndRegister(inAlice, outAlice, "alice", "Secret123!");
                helloAndRegister(inBob, outBob, "bob", "Secret123!");
                login(inAlice, outAlice, "alice", "Secret123!");
                login(inBob, outBob, "bob", "Secret123!");

                // Self block rejected
                send(outAlice, "{\"id\":\"b0\",\"type\":\"BLOCK_USER\",\"user\":\"alice\"}");
                assertEquals("BAD_REQUEST", awaitReply(inAlice, "b0").path("error").asText());

                // Alice blocks Bob (idempotent)
                send(outAlice, "{\"id\":\"b1\",\"type\":\"BLOCK_USER\",\"user\":\"bob\"}");
                assertTrue(awaitReply(inAlice, "b1").path("ok").asBoolean());
                send(outAlice, "{\"id\":\"b2\",\"type\":\"BLOCK_USER\",\"user\":\"bob\"}");
                assertTrue(awaitReply(inAlice, "b2").path("ok").asBoolean());

                send(outAlice, "{\"id\":\"bl\",\"type\":\"BLOCKED_LIST\"}");
                JsonNode bl = awaitReply(inAlice, "bl");
                assertEquals("bob", bl.path("blocked").get(0).asText());

                // Bob cannot send DM to Alice -> BLOCKED, nothing stored
                send(outBob, "{\"id\":\"m1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:alice\",\"text\":\"hi alice\"}");
                JsonNode m1 = awaitReply(inBob, "m1");
                assertFalse(m1.path("ok").asBoolean());
                assertEquals("BLOCKED", m1.path("error").asText());

                // Alice cannot send DM to Bob either -> BLOCKED
                send(outAlice, "{\"id\":\"m2\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"hi bob\"}");
                JsonNode m2 = awaitReply(inAlice, "m2");
                assertFalse(m2.path("ok").asBoolean());
                assertEquals("BLOCKED", m2.path("error").asText());

                // History remains empty
                send(outAlice, "{\"id\":\"h1\",\"type\":\"HISTORY\",\"conversation\":\"user:bob\",\"limit\":10}");
                assertEquals(0, awaitReply(inAlice, "h1").path("messages").size());

                // Presence USERS hides blocked user + lastSeen null
                send(outBob, "{\"id\":\"u1\",\"type\":\"USERS\"}");
                JsonNode u1 = awaitReply(inBob, "u1");
                List<String> onlineForBob = new ArrayList<>();
                u1.path("users").forEach(n -> onlineForBob.add(n.asText()));
                assertFalse(onlineForBob.contains("alice"));
                assertTrue(u1.path("lastSeen").path("alice").isMissingNode() || u1.path("lastSeen").path("alice").isNull());

                // Typing blocked
                send(outBob, "{\"id\":\"t1\",\"type\":\"TYPING\",\"conversation\":\"user:alice\",\"typing\":true}");
                assertEquals("BLOCKED", awaitReply(inBob, "t1").path("error").asText());

                // Group add blocked user -> BLOCKED
                send(outAlice, "{\"id\":\"gc\",\"type\":\"GROUP_CREATE\",\"name\":\"team\"}");
                assertTrue(awaitReply(inAlice, "gc").path("ok").asBoolean());
                send(outAlice, "{\"id\":\"ga\",\"type\":\"GROUP_ADD_MEMBER\",\"group\":\"team\",\"user\":\"bob\"}");
                assertEquals("BLOCKED", awaitReply(inAlice, "ga").path("error").asText());

                // Profile hides lastSeen and online when blocked
                send(outBob, "{\"id\":\"gp\",\"type\":\"GET_PROFILE\",\"user\":\"alice\"}");
                JsonNode gp = awaitReply(inBob, "gp");
                assertFalse(gp.path("online").asBoolean());
                assertTrue(gp.path("lastSeenAt").isNull());

                // Unblock restores normal DM & group add
                send(outAlice, "{\"id\":\"ub1\",\"type\":\"UNBLOCK_USER\",\"user\":\"bob\"}");
                assertTrue(awaitReply(inAlice, "ub1").path("ok").asBoolean());
                send(outBob, "{\"id\":\"m3\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:alice\",\"text\":\"unblocked now\"}");
                assertTrue(awaitReply(inBob, "m3").path("ok").asBoolean());
                send(outAlice, "{\"id\":\"ga2\",\"type\":\"GROUP_ADD_MEMBER\",\"group\":\"team\",\"user\":\"bob\"}");
                assertTrue(awaitReply(inAlice, "ga2").path("ok").asBoolean());
            }
        }
    }

    @Test
    void userAndMessageSearchAuthorizationEscapingAndNoQueryInLogs() throws Exception {
        String dbUrl = "jdbc:sqlite:" + tempDir.resolve("p24_search.db");
        Config cfg = Config.builder(0, dbUrl, "", "", 30)
                .messageRatePerSecond(50)
                .messageBurst(50)
                .build();

        List<String> loggedMessages = new ArrayList<>();
        Logger rootLogger = Logger.getLogger("com.surya.chat");
        Handler captureHandler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getMessage() != null) {
                    loggedMessages.add(record.getMessage());
                }
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        rootLogger.addHandler(captureHandler);

        try (ChatServer server = new ChatServer(cfg)) {
            server.bind();
            new Thread(server::acceptLoop, "p24-search-accept").start();
            int port = server.getPort();

            try (Socket sAlice = new Socket("127.0.0.1", port);
                 BufferedReader inAlice = reader(sAlice);
                 PrintWriter outAlice = writer(sAlice);
                 Socket sBob = new Socket("127.0.0.1", port);
                 BufferedReader inBob = reader(sBob);
                 PrintWriter outBob = writer(sBob);
                 Socket sCharlie = new Socket("127.0.0.1", port);
                 BufferedReader inCharlie = reader(sCharlie);
                 PrintWriter outCharlie = writer(sCharlie)) {

                helloAndRegister(inAlice, outAlice, "alice", "Secret123!");
                helloAndRegister(inBob, outBob, "bob_dev", "Secret123!");
                helloAndRegister(inCharlie, outCharlie, "charlie", "Secret123!");
                login(inAlice, outAlice, "alice", "Secret123!");
                login(inBob, outBob, "bob_dev", "Secret123!");
                login(inCharlie, outCharlie, "charlie", "Secret123!");

                // LIKE wildcard escaping: searching "%_" should NOT match "bob_dev" unless literal
                send(outAlice, "{\"id\":\"su1\",\"type\":\"SEARCH_USERS\",\"query\":\"bob_\",\"limit\":20}");
                JsonNode su1 = awaitReply(inAlice, "su1");
                assertEquals(1, su1.path("users").size());
                assertEquals("bob_dev", su1.path("users").get(0).path("username").asText());

                send(outAlice, "{\"id\":\"su2\",\"type\":\"SEARCH_USERS\",\"query\":\"%dev\",\"limit\":20}");
                JsonNode su2 = awaitReply(inAlice, "su2");
                assertEquals(0, su2.path("users").size());

                // Create group, send messages, delete one
                send(outAlice, "{\"id\":\"gc\",\"type\":\"GROUP_CREATE\",\"name\":\"proj\"}");
                assertTrue(awaitReply(inAlice, "gc").path("ok").asBoolean());
                send(outAlice, "{\"id\":\"ga\",\"type\":\"GROUP_ADD_MEMBER\",\"group\":\"proj\",\"user\":\"bob_dev\"}");
                assertTrue(awaitReply(inAlice, "ga").path("ok").asBoolean());

                send(outAlice, "{\"id\":\"gm1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:proj\",\"text\":\"SecretProjectAlpha launch\"}");
                assertTrue(awaitReply(inAlice, "gm1").path("ok").asBoolean());
                send(outAlice, "{\"id\":\"gm2\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:proj\",\"text\":\"SecretProjectAlpha deletedItem\"}");
                long delId = awaitReply(inAlice, "gm2").path("messageId").asLong();
                send(outAlice, "{\"id\":\"del\",\"type\":\"DELETE_MESSAGE\",\"messageId\":" + delId + "}");
                assertTrue(awaitReply(inAlice, "del").path("ok").asBoolean());

                // Charlie (non-member) gets NOT_A_MEMBER for group search, and 0 in global search
                send(outCharlie, "{\"id\":\"sm_c1\",\"type\":\"SEARCH_MESSAGES\",\"conversation\":\"group:proj\",\"query\":\"SecretProjectAlpha\"}");
                assertEquals("NOT_A_MEMBER", awaitReply(inCharlie, "sm_c1").path("error").asText());

                send(outCharlie, "{\"id\":\"sm_c2\",\"type\":\"SEARCH_MESSAGES\",\"query\":\"SecretProjectAlpha\"}");
                assertEquals(0, awaitReply(inCharlie, "sm_c2").path("results").size());

                // Bob finds only non-deleted message
                send(outBob, "{\"id\":\"sm_b1\",\"type\":\"SEARCH_MESSAGES\",\"conversation\":\"group:proj\",\"query\":\"SecretProjectAlpha\"}");
                JsonNode smB1 = awaitReply(inBob, "sm_b1");
                assertEquals(1, smB1.path("results").size());

                // Remove Bob -> Bob loses search access (both scoped and global)
                send(outAlice, "{\"id\":\"gr\",\"type\":\"GROUP_REMOVE_MEMBER\",\"group\":\"proj\",\"user\":\"bob_dev\"}");
                assertTrue(awaitReply(inAlice, "gr").path("ok").asBoolean());
                send(outBob, "{\"id\":\"sm_b2\",\"type\":\"SEARCH_MESSAGES\",\"query\":\"SecretProjectAlpha\"}");
                assertEquals(0, awaitReply(inBob, "sm_b2").path("results").size());
                send(outBob, "{\"id\":\"sm_b2s\",\"type\":\"SEARCH_MESSAGES\",\"conversation\":\"group:proj\",\"query\":\"SecretProjectAlpha\"}");
                assertEquals("NOT_A_MEMBER", awaitReply(inBob, "sm_b2s").path("error").asText());

                // Rejoin rule: Bob rejoins after 1.1s -> only sees messages sent AFTER rejoining
                Thread.sleep(1100);
                send(outAlice, "{\"id\":\"ga_re\",\"type\":\"GROUP_ADD_MEMBER\",\"group\":\"proj\",\"user\":\"bob_dev\"}");
                assertTrue(awaitReply(inAlice, "ga_re").path("ok").asBoolean());
                send(outBob, "{\"id\":\"sm_b3\",\"type\":\"SEARCH_MESSAGES\",\"conversation\":\"group:proj\",\"query\":\"SecretProjectAlpha\"}");
                assertEquals(0, awaitReply(inBob, "sm_b3").path("results").size());
                send(outAlice, "{\"id\":\"gm3\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:proj\",\"text\":\"SecretProjectAlpha postRejoin\"}");
                assertTrue(awaitReply(inAlice, "gm3").path("ok").asBoolean());
                send(outBob, "{\"id\":\"sm_b4\",\"type\":\"SEARCH_MESSAGES\",\"conversation\":\"group:proj\",\"query\":\"SecretProjectAlpha\"}");
                JsonNode smB4 = awaitReply(inBob, "sm_b4");
                assertEquals(1, smB4.path("results").size());
                assertTrue(smB4.path("results").get(0).path("snippet").asText().contains("postRejoin"));

                // Direct chat isolation: Alice & Bob send DM with SecretProjectAlpha; Charlie cannot see it
                send(outAlice, "{\"id\":\"dm1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob_dev\",\"text\":\"SecretProjectAlpha directMsg\"}");
                assertTrue(awaitReply(inAlice, "dm1").path("ok").asBoolean());
                send(outCharlie, "{\"id\":\"sm_c3\",\"type\":\"SEARCH_MESSAGES\",\"conversation\":\"user:alice\",\"query\":\"SecretProjectAlpha\"}");
                assertEquals(0, awaitReply(inCharlie, "sm_c3").path("results").size());
                send(outCharlie, "{\"id\":\"sm_c4\",\"type\":\"SEARCH_MESSAGES\",\"query\":\"SecretProjectAlpha\"}");
                assertEquals(0, awaitReply(inCharlie, "sm_c4").path("results").size());

                // LIKE wildcard & boolean operator escaping in SEARCH_MESSAGES must not widen results
                send(outBob, "{\"id\":\"sm_esc1\",\"type\":\"SEARCH_MESSAGES\",\"conversation\":\"group:proj\",\"query\":\"%postRejoin\"}");
                assertEquals(0, awaitReply(inBob, "sm_esc1").path("results").size());
                send(outBob, "{\"id\":\"sm_esc2\",\"type\":\"SEARCH_MESSAGES\",\"conversation\":\"group:proj\",\"query\":\"+SecretProjectAlpha*\"}");
                assertEquals(0, awaitReply(inBob, "sm_esc2").path("results").size());

                // Verify search query never appeared in logs
                for (String logLine : loggedMessages) {
                    assertFalse(logLine.contains("SecretProjectAlpha"), "Search query leaked to logs!");
                }
            }
        } finally {
            rootLogger.removeHandler(captureHandler);
        }
    }

    @Test
    void conversationSettingsPasswordChangeSessionRevocationAndRestartPersistence() throws Exception {
        String dbUrl = "jdbc:sqlite:" + tempDir.resolve("p24_settings.db");
        Config cfg = Config.builder(0, dbUrl, "", "", 30)
                .messageRatePerSecond(50)
                .messageBurst(50)
                .build();

        String oldOtherToken;
        String aliceToken1;
        String aliceToken2;

        try (ChatServer server = new ChatServer(cfg)) {
            server.bind();
            new Thread(server::acceptLoop, "p24-set-accept-1").start();
            int port = server.getPort();

            try (Socket s1 = new Socket("127.0.0.1", port);
                 BufferedReader in1 = reader(s1);
                 PrintWriter out1 = writer(s1);
                 Socket s2 = new Socket("127.0.0.1", port);
                 BufferedReader in2 = reader(s2);
                 PrintWriter out2 = writer(s2)) {

                JsonNode reg1 = helloAndRegister(in1, out1, "alice", "OldPass123!");
                oldOtherToken = reg1.path("token").asText();
                helloAndRegister(in2, out2, "bob", "OldPass123!");

                JsonNode login1 = login(in1, out1, "alice", "OldPass123!");
                aliceToken1 = login1.path("token").asText();
                assertNotNull(aliceToken1);

                // Conversation settings: archive + mute DM
                send(out1, "{\"id\":\"cs1\",\"type\":\"SET_CONVERSATION_SETTINGS\",\"conversation\":\"user:bob\",\"muted\":true,\"archived\":true}");
                JsonNode cs1 = awaitReply(in1, "cs1");
                assertTrue(cs1.path("ok").asBoolean());
                assertTrue(cs1.path("muted").asBoolean());
                assertTrue(cs1.path("archived").asBoolean());

                // Preferences + Profile + GET_PREFERENCES + SESSIONS_LIST + LOGOUT_OTHER_SESSIONS
                send(out1, "{\"id\":\"sp1\",\"type\":\"SET_PREFERENCES\",\"desktopNotifications\":true,\"notifyMentionsOrDms\":true,\"unarchiveOnMessage\":true}");
                assertTrue(awaitReply(in1, "sp1").path("desktopNotifications").asBoolean());

                send(out1, "{\"id\":\"gp_pref\",\"type\":\"GET_PREFERENCES\"}");
                JsonNode gpPref = awaitReply(in1, "gp_pref");
                assertTrue(gpPref.path("desktopNotifications").asBoolean());
                assertTrue(gpPref.path("notifyMentionsOrDms").asBoolean());
                assertTrue(gpPref.path("unarchiveOnMessage").asBoolean());

                send(out1, "{\"id\":\"up1\",\"type\":\"UPDATE_PROFILE\",\"displayName\":\"Alice W\",\"bio\":\"Hello world\"}");
                JsonNode up1 = awaitReply(in1, "up1");
                assertEquals("Alice W", up1.path("displayName").asText());
                assertEquals("Hello world", up1.path("bio").asText());

                // P6 avatar upload via Phase 2.3 HTTP endpoint + UPDATE_PROFILE + block check
                byte[] pngBytes = createMinimalPng();
                var http = java.net.http.HttpClient.newHttpClient();
                var upReq = java.net.http.HttpRequest.newBuilder()
                        .uri(java.net.URI.create("http://127.0.0.1:" + server.getFileHttpPort() + "/files/upload"))
                        .header("Authorization", "Bearer " + aliceToken1)
                        .header("X-Filename", "avatar.png")
                        .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(pngBytes))
                        .build();
                var upResp = http.send(upReq, java.net.http.HttpResponse.BodyHandlers.ofString());
                assertEquals(201, upResp.statusCode(), "Avatar upload failed: " + upResp.body());
                String avatarId = MAPPER.readTree(upResp.body()).path("attachment").path("id").asText();
                send(out1, "{\"id\":\"up_av\",\"type\":\"UPDATE_PROFILE\",\"avatarAttachmentId\":\"" + avatarId + "\"}");
                JsonNode upAv = awaitReply(in1, "up_av");
                assertTrue(upAv.path("ok").asBoolean(), "upAv failed: " + upAv);
                assertTrue(upAv.path("avatar").asBoolean(), "upAv missing avatar: " + upAv);
                assertEquals(avatarId, upAv.path("avatarAttachmentId").asText());

                // Bob can download Alice's avatar when not blocked, and gets 403 when blocked
                String bobToken = login(in2, out2, "bob", "OldPass123!").path("token").asText();
                var dlOk = http.send(java.net.http.HttpRequest.newBuilder()
                        .uri(java.net.URI.create("http://127.0.0.1:" + server.getFileHttpPort() + "/files/" + avatarId))
                        .header("Authorization", "Bearer " + bobToken)
                        .GET().build(), java.net.http.HttpResponse.BodyHandlers.discarding());
                assertEquals(200, dlOk.statusCode());

                send(out1, "{\"id\":\"blk_av\",\"type\":\"BLOCK_USER\",\"user\":\"bob\"}");
                assertTrue(awaitReply(in1, "blk_av").path("ok").asBoolean());
                var dlBlocked = http.send(java.net.http.HttpRequest.newBuilder()
                        .uri(java.net.URI.create("http://127.0.0.1:" + server.getFileHttpPort() + "/files/" + avatarId))
                        .header("Authorization", "Bearer " + bobToken)
                        .GET().build(), java.net.http.HttpResponse.BodyHandlers.discarding());
                assertEquals(403, dlBlocked.statusCode());
                send(out1, "{\"id\":\"ublk_av\",\"type\":\"UNBLOCK_USER\",\"user\":\"bob\"}");
                assertTrue(awaitReply(in1, "ublk_av").path("ok").asBoolean());

                // SESSIONS_LIST never exposes token values/hashes
                send(out1, "{\"id\":\"sl1\",\"type\":\"SESSIONS_LIST\"}");
                JsonNode sl1 = awaitReply(in1, "sl1");
                assertTrue(sl1.path("ok").asBoolean());
                assertTrue(sl1.path("sessions").size() >= 1);
                String sl1Json = sl1.toString();
                assertFalse(sl1Json.contains(aliceToken1));
                assertFalse(sl1Json.contains(oldOtherToken));

                // LOGOUT_OTHER_SESSIONS revokes oldOtherToken while keeping aliceToken1 active
                send(out1, "{\"id\":\"los1\",\"type\":\"LOGOUT_OTHER_SESSIONS\"}");
                assertTrue(awaitReply(in1, "los1").path("ok").asBoolean());
                try (Socket sCheck = new Socket("127.0.0.1", port);
                     BufferedReader inC = reader(sCheck);
                     PrintWriter outC = writer(sCheck)) {
                    hello(inC, outC);
                    send(outC, "{\"id\":\"res_los\",\"type\":\"RESUME\",\"token\":\"" + oldOtherToken + "\"}");
                    assertEquals("INVALID_TOKEN", awaitReply(inC, "res_los").path("error").asText());
                }

                // Wrong old password -> WRONG_PASSWORD
                send(out1, "{\"id\":\"cp_bad\",\"type\":\"CHANGE_PASSWORD\",\"oldPassword\":\"WrongPass!\",\"newPassword\":\"NewPass123!\"}");
                assertEquals("WRONG_PASSWORD", awaitReply(in1, "cp_bad").path("error").asText());

                // Change password succeeds
                send(out1, "{\"id\":\"cp_ok\",\"type\":\"CHANGE_PASSWORD\",\"oldPassword\":\"OldPass123!\",\"newPassword\":\"NewPass123!\"}");
                assertTrue(awaitReply(in1, "cp_ok").path("ok").asBoolean());
            }

            // Old other session token cannot RESUME after password change
            try (Socket sResume = new Socket("127.0.0.1", port);
                 BufferedReader inR = reader(sResume);
                 PrintWriter outR = writer(sResume)) {
                hello(inR, outR);
                send(outR, "{\"id\":\"res1\",\"type\":\"RESUME\",\"token\":\"" + oldOtherToken + "\"}");
                JsonNode res1 = awaitReply(inR, "res1");
                assertFalse(res1.path("ok").asBoolean(), "Expected RESUME to fail, got: " + res1);
                assertEquals("INVALID_TOKEN", res1.path("error").asText(), "Full reply: " + res1);

                // Login with new password works and gives token2
                JsonNode login2 = login(inR, outR, "alice", "NewPass123!");
                aliceToken2 = login2.path("token").asText();
                assertFalse(aliceToken2.isBlank());
            }
        }

        // Restart server and verify settings & profile persist
        try (ChatServer server2 = new ChatServer(cfg)) {
            server2.bind();
            new Thread(server2::acceptLoop, "p24-set-accept-2").start();
            int port = server2.getPort();

            try (Socket s1 = new Socket("127.0.0.1", port);
                 BufferedReader in1 = reader(s1);
                 PrintWriter out1 = writer(s1)) {
                hello(in1, out1);
                send(out1, "{\"id\":\"res2\",\"type\":\"RESUME\",\"token\":\"" + aliceToken2 + "\"}");
                assertTrue(awaitReply(in1, "res2").path("ok").asBoolean());

                send(out1, "{\"id\":\"csl\",\"type\":\"CONVERSATION_SETTINGS_LIST\"}");
                JsonNode csl = awaitReply(in1, "csl");
                assertEquals(1, csl.path("settings").size());
                assertTrue(csl.path("settings").get(0).path("archived").asBoolean());

                send(out1, "{\"id\":\"gp2\",\"type\":\"GET_PROFILE\",\"user\":\"alice\"}");
                assertEquals("Alice W", awaitReply(in1, "gp2").path("displayName").asText());

                // M10 last seen: bob disconnected earlier, so bob's lastSeenAt is non-null for non-blocked alice
                send(out1, "{\"id\":\"gp_bob\",\"type\":\"GET_PROFILE\",\"user\":\"bob\"}");
                JsonNode gpBob = awaitReply(in1, "gp_bob");
                assertFalse(gpBob.path("online").asBoolean());
                assertFalse(gpBob.path("lastSeenAt").isNull());
            }
        }
    }

    private static byte[] createMinimalPng() throws IOException {
        var img = new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var baos = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }

    private static BufferedReader reader(Socket s) throws IOException {
        return new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
    }

    private static PrintWriter writer(Socket s) throws IOException {
        return new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);
    }

    private static void send(PrintWriter out, String json) {
        out.println(json);
    }

    private static void hello(BufferedReader in, PrintWriter out) throws IOException {
        send(out, "{\"id\":\"h\",\"type\":\"HELLO\",\"protocol\":2}");
        awaitReply(in, "h");
    }

    private static JsonNode helloAndRegister(BufferedReader in, PrintWriter out, String user, String pass) throws IOException {
        hello(in, out);
        send(out, "{\"id\":\"reg_" + user + "\",\"type\":\"REGISTER\",\"username\":\"" + user + "\",\"password\":\"" + pass + "\"}");
        JsonNode r = awaitReply(in, "reg_" + user);
        assertTrue(r.path("ok").asBoolean());
        return r;
    }

    private static JsonNode login(BufferedReader in, PrintWriter out, String user, String pass) throws IOException {
        send(out, "{\"id\":\"log_" + user + "\",\"type\":\"LOGIN\",\"username\":\"" + user + "\",\"password\":\"" + pass + "\"}");
        JsonNode r = awaitReply(in, "log_" + user);
        assertTrue(r.path("ok").asBoolean(), "Expected login ok for " + user + " but got " + r);
        return r;
    }

    private static JsonNode awaitReply(BufferedReader in, String id) throws IOException {
        String line;
        while ((line = in.readLine()) != null) {
            JsonNode node = MAPPER.readTree(line);
            if (id.equals(node.path("id").asText())) {
                return node;
            }
        }
        throw new IOException("EOF waiting for reply id=" + id);
    }
}
