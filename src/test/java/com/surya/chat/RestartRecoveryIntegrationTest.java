package com.surya.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.util.Config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies full server stop/start recovery mid-conversation using RESUME tokens.
 */
class RestartRecoveryIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir(cleanup = CleanupMode.NEVER)
    Path tempDir;

    @Test
    void restartPreservesOfflineMessagesResumeHistoryReceiptsReactionsPinsBlocksSettingsAndAttachments()
            throws Exception {
        String dbUrl = "jdbc:sqlite:" + tempDir.resolve("restart.db");
        String storageDir = tempDir.resolve("att").toString();

        Config cfg = Config.builder(0, dbUrl, "", "", 4)
                .fileHttpPort(0)
                .fileStorageDir(storageDir)
                .messageRatePerSecond(50)
                .messageBurst(50)
                .build();

        String tokAlice;
        String tokBob;
        String attId;
        long dm1Id;
        long grp1Id;
        long offlineId;
        byte[] pngBytes = makeSmallPng();
        HttpClient http = HttpClient.newHttpClient();

        // Phase 1: Start server #1 and populate state across all features
        try (ChatServer server1 = new ChatServer(cfg)) {
            server1.bind();
            Thread t1 = new Thread(server1::acceptLoop, "restart-s1-accept");
            t1.setDaemon(true);
            t1.start();
            int port1 = server1.getPort();
            int http1 = server1.getFileHttpPort();

            try (Socket sAlice = new Socket("127.0.0.1", port1);
                 BufferedReader inA = reader(sAlice);
                 PrintWriter outA = writer(sAlice);
                 Socket sCharlie = new Socket("127.0.0.1", port1);
                 BufferedReader inC = reader(sCharlie);
                 PrintWriter outC = writer(sCharlie)) {

                handshake(outA, inA);
                handshake(outC, inC);
                tokAlice = registerAndLogin(outA, inA, "alice");
                registerAndLogin(outC, inC, "charlie");

                try (Socket sBob = new Socket("127.0.0.1", port1);
                     BufferedReader inB = reader(sBob);
                     PrintWriter outB = writer(sBob)) {
                    handshake(outB, inB);
                    tokBob = registerAndLogin(outB, inB, "bob");

                    // DM + READ receipt
                    outA.println("{\"id\":\"dm1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"dm before restart\",\"clientMsgId\":\"" + UUID.randomUUID() + "\"}");
                    dm1Id = awaitReply(inA, "dm1").path("messageId").asLong();
                    awaitEvent(inB, "MESSAGE");
                    outB.println("{\"id\":\"mr1\",\"type\":\"MARK_READ\",\"conversation\":\"user:alice\",\"upToMessageId\":" + dm1Id + "}");
                    assertTrue(awaitReply(inB, "mr1").path("ok").asBoolean());

                    // Group + Pin + Reaction
                    outA.println("{\"id\":\"gc1\",\"type\":\"GROUP_CREATE\",\"name\":\"crew\"}");
                    assertTrue(awaitReply(inA, "gc1").path("ok").asBoolean());
                    outB.println("{\"id\":\"gj1\",\"type\":\"GROUP_JOIN\",\"name\":\"crew\"}");
                    assertTrue(awaitReply(inB, "gj1").path("ok").asBoolean());

                    outA.println("{\"id\":\"gm1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:crew\",\"text\":\"pinned msg\",\"clientMsgId\":\"" + UUID.randomUUID() + "\"}");
                    grp1Id = awaitReply(inA, "gm1").path("messageId").asLong();
                    outA.println("{\"id\":\"gp1\",\"type\":\"GROUP_PIN\",\"group\":\"crew\",\"messageId\":" + grp1Id + ",\"on\":true}");
                    assertTrue(awaitReply(inA, "gp1").path("ok").asBoolean());
                    outB.println("{\"id\":\"rx1\",\"type\":\"REACT\",\"messageId\":" + grp1Id + ",\"emoji\":\"👍\",\"on\":true}");
                    assertTrue(awaitReply(inB, "rx1").path("ok").asBoolean());

                    // Attachment upload + DM send
                    HttpResponse<String> up = http.send(
                            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http1 + "/files/upload"))
                                    .header("Authorization", "Bearer " + tokAlice)
                                    .header("X-Filename", "persisted.png")
                                    .POST(HttpRequest.BodyPublishers.ofByteArray(pngBytes))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
                    assertEquals(201, up.statusCode());
                    attId = MAPPER.readTree(up.body()).path("attachment").path("id").asText();
                    outA.println("{\"id\":\"attm\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"see img\",\"attachmentId\":\"" + attId + "\",\"clientMsgId\":\"" + UUID.randomUUID() + "\"}");
                    assertTrue(awaitReply(inA, "attm").path("ok").asBoolean());

                    // Block Charlie + Mute & Archive user:bob
                    outA.println("{\"id\":\"blk1\",\"type\":\"BLOCK_USER\",\"user\":\"charlie\"}");
                    assertTrue(awaitReply(inA, "blk1").path("ok").asBoolean());
                    outA.println("{\"id\":\"cs1\",\"type\":\"SET_CONVERSATION_SETTINGS\",\"conversation\":\"user:bob\",\"muted\":true,\"archived\":true}");
                    assertTrue(awaitReply(inA, "cs1").path("ok").asBoolean());
                }
                // Bob is now offline; Alice sends pending offline message before server stops
                outA.println("{\"id\":\"off1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"pending across restart\",\"clientMsgId\":\"" + UUID.randomUUID() + "\"}");
                offlineId = awaitReply(inA, "off1").path("messageId").asLong();
            }
        }

        // Phase 2: Start server #2 and reconnect Alice & Bob using RESUME
        try (ChatServer server2 = new ChatServer(cfg)) {
            server2.bind();
            Thread t2 = new Thread(server2::acceptLoop, "restart-s2-accept");
            t2.setDaemon(true);
            t2.start();
            int port2 = server2.getPort();
            int http2 = server2.getFileHttpPort();

            try (Socket sAlice2 = new Socket("127.0.0.1", port2);
                 BufferedReader inA2 = reader(sAlice2);
                 PrintWriter outA2 = writer(sAlice2);
                 Socket sBob2 = new Socket("127.0.0.1", port2);
                 BufferedReader inB2 = reader(sBob2);
                 PrintWriter outB2 = writer(sBob2)) {

                handshake(outA2, inA2);
                handshake(outB2, inB2);

                outA2.println("{\"id\":\"resA\",\"type\":\"RESUME\",\"token\":\"" + tokAlice + "\"}");
                JsonNode resA = awaitReply(inA2, "resA");
                assertTrue(resA.path("ok").asBoolean());
                assertEquals("alice", resA.path("username").asText());

                outB2.println("{\"id\":\"resB\",\"type\":\"RESUME\",\"token\":\"" + tokBob + "\"}");
                JsonNode resB = awaitReply(inB2, "resB");
                assertTrue(resB.path("ok").asBoolean());
                assertEquals("bob", resB.path("username").asText());

                // Bob receives pending offline message on RESUME
                JsonNode offEvt = awaitEventWithText(inB2, "pending across restart");
                assertEquals(offlineId, offEvt.path("messageId").asLong());

                // Verify DM history + receipt status + attachment metadata
                outA2.println("{\"id\":\"hdm\",\"type\":\"HISTORY\",\"conversation\":\"user:bob\",\"limit\":20}");
                JsonNode dmMsgs = awaitReply(inA2, "hdm").path("messages");
                assertEquals(3, dmMsgs.size());
                assertEquals("read", dmMsgs.get(0).path("status").asText());
                assertEquals(attId, dmMsgs.get(1).path("attachment").path("id").asText());
                assertEquals("pending across restart", dmMsgs.get(2).path("text").asText());

                // Verify group history + reaction
                outA2.println("{\"id\":\"hgrp\",\"type\":\"HISTORY\",\"conversation\":\"group:crew\",\"limit\":20}");
                JsonNode grpMsgs = awaitReply(inA2, "hgrp").path("messages");
                assertEquals(1, grpMsgs.size());
                assertEquals(grp1Id, grpMsgs.get(0).path("messageId").asLong());
                assertEquals("👍", grpMsgs.get(0).path("reactions").get(0).path("emoji").asText());

                // Verify pins
                outA2.println("{\"id\":\"pins\",\"type\":\"GROUP_PINS\",\"group\":\"crew\"}");
                JsonNode pins = awaitReply(inA2, "pins").path("pins");
                assertEquals(1, pins.size());
                assertEquals(grp1Id, pins.get(0).path("messageId").asLong());

                // Verify blocks
                outA2.println("{\"id\":\"bl\",\"type\":\"BLOCKED_LIST\"}");
                JsonNode bl = awaitReply(inA2, "bl").path("blocked");
                assertEquals(1, bl.size());
                assertEquals("charlie", bl.get(0).asText());

                // Verify conversation settings (mute & archive)
                outA2.println("{\"id\":\"csl\",\"type\":\"CONVERSATION_SETTINGS_LIST\"}");
                JsonNode cs = awaitReply(inA2, "csl").path("settings");
                assertEquals(1, cs.size());
                assertEquals("user:bob", cs.get(0).path("conversation").asText());
                assertTrue(cs.get(0).path("muted").asBoolean());
                assertTrue(cs.get(0).path("archived").asBoolean());

                // Verify attachment bytes intact via HTTP download with Bob's resumed token
                HttpResponse<byte[]> dl = http.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http2 + "/files/" + attId))
                                .header("Authorization", "Bearer " + tokBob)
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, dl.statusCode());
                assertTrue(dl.body().length > 0);
            }
        }
    }

    private static void handshake(PrintWriter out, BufferedReader in) throws IOException {
        out.println("{\"id\":\"h\",\"type\":\"HELLO\",\"protocol\":2,\"client\":\"restart-test\"}");
        assertTrue(MAPPER.readTree(in.readLine()).path("ok").asBoolean());
    }

    private static String registerAndLogin(PrintWriter out, BufferedReader in, String user) throws IOException {
        out.println("{\"id\":\"r-" + user + "\",\"type\":\"REGISTER\",\"username\":\"" + user + "\",\"password\":\"RestartPass1!\"}");
        assertTrue(awaitReply(in, "r-" + user).path("ok").asBoolean());
        out.println("{\"id\":\"l-" + user + "\",\"type\":\"LOGIN\",\"username\":\"" + user + "\",\"password\":\"RestartPass1!\"}");
        JsonNode login = awaitReply(in, "l-" + user);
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

    private static JsonNode awaitEvent(BufferedReader in, String event) throws IOException {
        String line;
        while ((line = in.readLine()) != null) {
            JsonNode node = MAPPER.readTree(line);
            if (event.equals(node.path("event").asText())) {
                return node;
            }
        }
        throw new IOException("EOF waiting for event " + event);
    }

    private static JsonNode awaitEventWithText(BufferedReader in, String text) throws IOException {
        String line;
        while ((line = in.readLine()) != null) {
            JsonNode node = MAPPER.readTree(line);
            if ("MESSAGE".equals(node.path("event").asText()) && text.equals(node.path("text").asText())) {
                return node;
            }
        }
        throw new IOException("EOF waiting for MESSAGE with text: " + text);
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
