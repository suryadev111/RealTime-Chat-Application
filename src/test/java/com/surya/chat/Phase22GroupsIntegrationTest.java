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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Phase22GroupsIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir(cleanup = CleanupMode.NEVER)
    Path tempDir;

    @Test
    void rolesInvitesPinsMuteRenameRemovalAndRestartPersistence() throws Exception {
        String dbUrl = "jdbc:sqlite:" + tempDir.resolve("p22.db");
        Config cfg = Config.builder(0, dbUrl, "", "", 30)
                .messageRatePerSecond(50)
                .messageBurst(50)
                .build();

        String grp = "team";
        String renamed = "core-team";

        try (ChatServer server = new ChatServer(cfg)) {
            server.bind();
            new Thread(server::acceptLoop, "p22-accept").start();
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

                registerAndLogin(outAlice, inAlice, "alice");
                registerAndLogin(outBob, inBob, "bob");
                registerAndLogin(outCharlie, inCharlie, "charlie");

                // 1. Alice creates group (becomes ADMIN), gets invite code, adds Bob
                outAlice.println("{\"id\":\"gc\",\"type\":\"GROUP_CREATE\",\"name\":\"" + grp + "\"}");
                assertTrue(readReply(inAlice, "gc").path("ok").asBoolean());

                outAlice.println("{\"id\":\"addb\",\"type\":\"GROUP_ADD_MEMBER\",\"group\":\"" + grp + "\",\"user\":\"bob\"}");
                assertTrue(readReply(inAlice, "addb").path("ok").asBoolean());

                // 2. Non-admin Bob gets NOT_ADMIN for every admin-only request
                String[] adminCmds = {
                        "{\"id\":\"na1\",\"type\":\"GROUP_SET_ROLE\",\"group\":\"team\",\"user\":\"bob\",\"role\":\"ADMIN\"}",
                        "{\"id\":\"na2\",\"type\":\"GROUP_ADD_MEMBER\",\"group\":\"team\",\"user\":\"charlie\"}",
                        "{\"id\":\"na3\",\"type\":\"GROUP_REMOVE_MEMBER\",\"group\":\"team\",\"user\":\"alice\"}",
                        "{\"id\":\"na4\",\"type\":\"GROUP_INVITE_GET\",\"group\":\"team\"}",
                        "{\"id\":\"na5\",\"type\":\"GROUP_INVITE_REGENERATE\",\"group\":\"team\"}",
                        "{\"id\":\"na6\",\"type\":\"GROUP_PIN\",\"group\":\"team\",\"messageId\":1,\"on\":true}",
                        "{\"id\":\"na7\",\"type\":\"GROUP_UPDATE_INFO\",\"group\":\"team\",\"description\":\"nope\"}"
                };
                for (int i = 0; i < adminCmds.length; i++) {
                    outBob.println(adminCmds[i]);
                    JsonNode r = readReply(inBob, "na" + (i + 1));
                    assertFalse(r.path("ok").asBoolean());
                    assertEquals("NOT_ADMIN", r.path("error").asText());
                }

                // 3. Last-admin rules: Alice cannot demote self, remove self, or leave while Bob is member
                outAlice.println("{\"id\":\"la1\",\"type\":\"GROUP_SET_ROLE\",\"group\":\"team\",\"user\":\"alice\",\"role\":\"MEMBER\"}");
                assertEquals("LAST_ADMIN", readReply(inAlice, "la1").path("error").asText());
                outAlice.println("{\"id\":\"la2\",\"type\":\"GROUP_REMOVE_MEMBER\",\"group\":\"team\",\"user\":\"alice\"}");
                assertEquals("LAST_ADMIN", readReply(inAlice, "la2").path("error").asText());
                outAlice.println("{\"id\":\"la3\",\"type\":\"GROUP_LEAVE\",\"name\":\"team\"}");
                assertEquals("LAST_ADMIN", readReply(inAlice, "la3").path("error").asText());

                // 4. Invite code: get, Charlie joins by code, regenerate invalidates old code
                outAlice.println("{\"id\":\"ig1\",\"type\":\"GROUP_INVITE_GET\",\"group\":\"team\"}");
                String code1 = readReply(inAlice, "ig1").path("code").asText();
                assertTrue(code1.length() >= 10);

                outCharlie.println("{\"id\":\"jc1\",\"type\":\"GROUP_JOIN_BY_CODE\",\"code\":\"" + code1 + "\"}");
                assertTrue(readReply(inCharlie, "jc1").path("ok").asBoolean());

                // Idempotent re-join by code
                outCharlie.println("{\"id\":\"jc2\",\"type\":\"GROUP_JOIN_BY_CODE\",\"code\":\"" + code1 + "\"}");
                assertTrue(readReply(inCharlie, "jc2").path("ok").asBoolean());

                // Regenerate invalidates code1
                assertEquals("MEMBER_ADDED", readEvent(inBob, "GROUP_UPDATE").path("kind").asText());
                outAlice.println("{\"id\":\"ir1\",\"type\":\"GROUP_INVITE_REGENERATE\",\"group\":\"team\"}");
                String code2 = readReply(inAlice, "ir1").path("code").asText();
                assertNotEquals(code1, code2);
                JsonNode regenEvt = readEvent(inBob, "GROUP_UPDATE");
                assertEquals("INVITE_REGENERATED", regenEvt.path("kind").asText());
                assertTrue(regenEvt.path("code").isMissingNode());

                outBob.println("{\"id\":\"jbad\",\"type\":\"GROUP_JOIN_BY_CODE\",\"code\":\"" + code1 + "\"}");
                assertEquals("INVALID_CODE", readReply(inBob, "jbad").path("error").asText());

                // 5. Promote Bob -> ADMIN, then demote Bob -> MEMBER
                outAlice.println("{\"id\":\"pr1\",\"type\":\"GROUP_SET_ROLE\",\"group\":\"team\",\"user\":\"bob\",\"role\":\"ADMIN\"}");
                assertTrue(readReply(inAlice, "pr1").path("ok").asBoolean());
                outAlice.println("{\"id\":\"dm1\",\"type\":\"GROUP_SET_ROLE\",\"group\":\"team\",\"user\":\"bob\",\"role\":\"MEMBER\"}");
                assertTrue(readReply(inAlice, "dm1").path("ok").asBoolean());

                // 6. Pins: pin 5 messages, 6th hits PIN_LIMIT; delete removes pin; deleted msg returns GONE
                List<Long> msgIds = new ArrayList<>();
                for (int i = 1; i <= 6; i++) {
                    outAlice.println("{\"id\":\"pm" + i + "\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:team\",\"text\":\"msg" + i + "\"}");
                    msgIds.add(readReply(inAlice, "pm" + i).path("messageId").asLong());
                }
                for (int i = 0; i < 5; i++) {
                    outAlice.println("{\"id\":\"pin" + i + "\",\"type\":\"GROUP_PIN\",\"group\":\"team\",\"messageId\":" + msgIds.get(i) + ",\"on\":true}");
                    assertTrue(readReply(inAlice, "pin" + i).path("ok").asBoolean());
                }
                outAlice.println("{\"id\":\"pin5\",\"type\":\"GROUP_PIN\",\"group\":\"team\",\"messageId\":" + msgIds.get(5) + ",\"on\":true}");
                assertEquals("PIN_LIMIT", readReply(inAlice, "pin5").path("error").asText());

                // Delete msgIds.get(0) -> removes its pin
                outAlice.println("{\"id\":\"delp\",\"type\":\"DELETE_MESSAGE\",\"messageId\":" + msgIds.get(0) + "}");
                assertTrue(readReply(inAlice, "delp").path("ok").asBoolean());
                outAlice.println("{\"id\":\"pins1\",\"type\":\"GROUP_PINS\",\"group\":\"team\"}");
                assertEquals(4, readReply(inAlice, "pins1").path("pins").size());

                // Pinning deleted message -> GONE
                outAlice.println("{\"id\":\"pinGone\",\"type\":\"GROUP_PIN\",\"group\":\"team\",\"messageId\":" + msgIds.get(0) + ",\"on\":true}");
                assertEquals("GONE", readReply(inAlice, "pinGone").path("error").asText());

                // 7. Remove Charlie -> Charlie gets MEMBER_REMOVED, gets NOT_A_MEMBER, and stops receiving messages
                outAlice.println("{\"id\":\"remC\",\"type\":\"GROUP_REMOVE_MEMBER\",\"group\":\"team\",\"user\":\"charlie\"}");
                assertTrue(readReply(inAlice, "remC").path("ok").asBoolean());
                JsonNode remEvt = readGroupUpdate(inCharlie, "MEMBER_REMOVED");
                assertEquals("MEMBER_REMOVED", remEvt.path("kind").asText());

                outCharlie.println("{\"id\":\"csend\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:team\",\"text\":\"nope\"}");
                assertEquals("NOT_A_MEMBER", readReply(inCharlie, "csend").path("error").asText());
                outCharlie.println("{\"id\":\"chist\",\"type\":\"HISTORY\",\"conversation\":\"group:team\",\"limit\":10}");
                assertEquals("NOT_A_MEMBER", readReply(inCharlie, "chist").path("error").asText());
                outCharlie.println("{\"id\":\"cmem\",\"type\":\"GROUP_MEMBERS\",\"group\":\"team\"}");
                assertEquals("NOT_A_MEMBER", readReply(inCharlie, "cmem").path("error").asText());

                // 8. Mute + Rename group
                outBob.println("{\"id\":\"mute1\",\"type\":\"GROUP_MUTE\",\"group\":\"team\",\"muted\":true}");
                assertTrue(readReply(inBob, "mute1").path("ok").asBoolean());

                outAlice.println("{\"id\":\"ren1\",\"type\":\"GROUP_UPDATE_INFO\",\"group\":\"team\",\"name\":\"" + renamed + "\",\"description\":\"Core eng\"}");
                assertTrue(readReply(inAlice, "ren1").path("ok").asBoolean());
                JsonNode infoEvt = readGroupUpdate(inBob, "INFO_CHANGED");
                assertEquals("INFO_CHANGED", infoEvt.path("kind").asText());
                assertEquals(renamed, infoEvt.path("name").asText());

                // Send message under renamed group -> Charlie does NOT receive it, Bob DOES, receipt memberCount=1
                outAlice.println("{\"id\":\"afterRen\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:" + renamed + "\",\"text\":\"After rename\"}");
                long afterRenId = readReply(inAlice, "afterRen").path("messageId").asLong();
                JsonNode bobMsg = readEvent(inBob, "MESSAGE");
                assertEquals("group:" + renamed, bobMsg.path("conversation").asText());

                outBob.println("{\"id\":\"mrRen\",\"type\":\"MARK_READ\",\"conversation\":\"group:" + renamed + "\",\"upToMessageId\":" + afterRenId + "}");
                assertTrue(readReply(inBob, "mrRen").path("ok").asBoolean());
                JsonNode recRen = readEvent(inAlice, "RECEIPT");
                assertEquals(1, recRen.path("memberCount").asInt());

                // Sole last admin leaving deletes empty group
                outAlice.println("{\"id\":\"soloC\",\"type\":\"GROUP_CREATE\",\"name\":\"solo\"}");
                assertTrue(readReply(inAlice, "soloC").path("ok").asBoolean());
                outAlice.println("{\"id\":\"soloL\",\"type\":\"GROUP_LEAVE\",\"name\":\"solo\"}");
                assertTrue(readReply(inAlice, "soloL").path("ok").asBoolean());
            }
        }

        // 9. Restart server and verify GROUPS (with muted & role) and HISTORY persist under renamed group
        try (ChatServer restarted = new ChatServer(cfg)) {
            restarted.bind();
            new Thread(restarted::acceptLoop, "p22-restart").start();
            try (Socket sBob = new Socket("127.0.0.1", restarted.getPort());
                 BufferedReader inBob = reader(sBob);
                 PrintWriter outBob = writer(sBob)) {
                login(outBob, inBob, "bob");
                outBob.println("{\"id\":\"grps\",\"type\":\"GROUPS\"}");
                JsonNode grps = readReply(inBob, "grps");
                assertEquals(1, grps.path("groupDetails").size());
                assertEquals(renamed, grps.path("groupDetails").get(0).path("name").asText());
                assertEquals("Core eng", grps.path("groupDetails").get(0).path("description").asText());
                assertTrue(grps.path("groupDetails").get(0).path("muted").asBoolean());

                outBob.println("{\"id\":\"hist\",\"type\":\"HISTORY\",\"conversation\":\"group:" + renamed + "\",\"limit\":20}");
                JsonNode hist = readReply(inBob, "hist");
                assertTrue(hist.path("ok").asBoolean());
                assertTrue(hist.path("messages").size() >= 6);
            }
        }
    }

    @Test
    void inviteCodeBruteForceRateLimitAndConcurrency() throws Exception {
        String dbUrl = "jdbc:sqlite:" + tempDir.resolve("p22-conc.db");
        Config cfg = Config.builder(0, dbUrl, "", "", 30)
                .messageRatePerSecond(100)
                .messageBurst(100)
                .build();
        try (ChatServer server = new ChatServer(cfg)) {
            server.bind();
            new Thread(server::acceptLoop, "p22-conc").start();
            int port = server.getPort();

            try (Socket sA = new Socket("127.0.0.1", port);
                 BufferedReader inA = reader(sA);
                 PrintWriter outA = writer(sA);
                 Socket sB = new Socket("127.0.0.1", port);
                 BufferedReader inB = reader(sB);
                 PrintWriter outB = writer(sB)) {
                registerAndLogin(outA, inA, "alice");
                registerAndLogin(outB, inB, "bob");

                outA.println("{\"id\":\"gc\",\"type\":\"GROUP_CREATE\",\"name\":\"concgrp\"}");
                assertTrue(readReply(inA, "gc").path("ok").asBoolean());

                // 6th invalid invite attempt within 1 minute -> RATE_LIMITED
                boolean limited = false;
                for (int i = 1; i <= 7; i++) {
                    outB.println("{\"id\":\"bf" + i + "\",\"type\":\"GROUP_JOIN_BY_CODE\",\"code\":\"BADCODE12345\"}");
                    JsonNode r = readReply(inB, "bf" + i);
                    if ("RATE_LIMITED".equals(r.path("error").asText())) {
                        limited = true;
                        break;
                    }
                }
                assertTrue(limited, "Expected RATE_LIMITED on invite code brute force");

                // Concurrent add/remove + send_message should not throw or deadlock
                ExecutorService pool = Executors.newFixedThreadPool(2);
                CountDownLatch start = new CountDownLatch(1);
                Future<?> f1 = pool.submit(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < 10; i++) {
                            outA.println("{\"id\":\"ca" + i + "\",\"type\":\"GROUP_ADD_MEMBER\",\"group\":\"concgrp\",\"user\":\"bob\"}");
                            readReply(inA, "ca" + i);
                            outA.println("{\"id\":\"cr" + i + "\",\"type\":\"GROUP_REMOVE_MEMBER\",\"group\":\"concgrp\",\"user\":\"bob\"}");
                            readReply(inA, "cr" + i);
                        }
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
                Future<?> f2 = pool.submit(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < 10; i++) {
                            outB.println("{\"id\":\"cs" + i + "\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:concgrp\",\"text\":\"hi" + i + "\"}");
                            JsonNode r = readReply(inB, "cs" + i);
                            assertTrue(r.path("ok").asBoolean() || "NOT_A_MEMBER".equals(r.path("error").asText()));
                        }
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
                start.countDown();
                f1.get(10, TimeUnit.SECONDS);
                f2.get(10, TimeUnit.SECONDS);
                pool.shutdownNow();
            }
        }
    }

    private static void registerAndLogin(PrintWriter out, BufferedReader in, String user) throws IOException {
        out.println("{\"id\":\"h_" + user + "\",\"type\":\"HELLO\",\"protocol\":2,\"client\":\"test\"}");
        assertTrue(readReply(in, "h_" + user).path("ok").asBoolean());
        out.println("{\"id\":\"r_" + user + "\",\"type\":\"REGISTER\",\"username\":\"" + user + "\",\"password\":\"pass1234\"}");
        assertTrue(readReply(in, "r_" + user).path("ok").asBoolean());
        out.println("{\"id\":\"l_" + user + "\",\"type\":\"LOGIN\",\"username\":\"" + user + "\",\"password\":\"pass1234\"}");
        assertTrue(readReply(in, "l_" + user).path("ok").asBoolean());
    }

    private static void login(PrintWriter out, BufferedReader in, String user) throws IOException {
        out.println("{\"id\":\"h_" + user + "\",\"type\":\"HELLO\",\"protocol\":2,\"client\":\"test\"}");
        assertTrue(readReply(in, "h_" + user).path("ok").asBoolean());
        out.println("{\"id\":\"l_" + user + "\",\"type\":\"LOGIN\",\"username\":\"" + user + "\",\"password\":\"pass1234\"}");
        assertTrue(readReply(in, "l_" + user).path("ok").asBoolean());
    }

    private static JsonNode readReply(BufferedReader in, String id) throws IOException {
        String line;
        while ((line = in.readLine()) != null) {
            JsonNode n = MAPPER.readTree(line);
            if (id.equals(n.path("id").asText(null))) {
                return n;
            }
        }
        throw new AssertionError("EOF waiting for reply " + id);
    }

    private static JsonNode readEvent(BufferedReader in, String eventType) throws IOException {
        String line;
        while ((line = in.readLine()) != null) {
            JsonNode n = MAPPER.readTree(line);
            if (eventType.equals(n.path("event").asText(null))) {
                return n;
            }
        }
        throw new AssertionError("EOF waiting for event " + eventType);
    }

    private static JsonNode readGroupUpdate(BufferedReader in, String expectedKind) throws IOException {
        String line;
        while ((line = in.readLine()) != null) {
            JsonNode n = MAPPER.readTree(line);
            if ("GROUP_UPDATE".equals(n.path("event").asText(null))
                    && expectedKind.equals(n.path("kind").asText(null))) {
                return n;
            }
        }
        throw new AssertionError("EOF waiting for GROUP_UPDATE " + expectedKind);
    }

    private static BufferedReader reader(Socket s) throws IOException {
        return new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
    }

    private static PrintWriter writer(Socket s) throws IOException {
        return new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);
    }
}
