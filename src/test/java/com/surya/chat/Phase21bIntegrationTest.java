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
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Phase21bIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir(cleanup = CleanupMode.NEVER)
    Path tempDir;

    @Test
    void receiptsPrivacyTypingAndReactionsEndToEnd() throws Exception {
        String dbUrl = "jdbc:sqlite:" + tempDir.resolve("p21b.db");
        Config cfg = Config.builder(0, dbUrl, "", "", 30)
                .messageRatePerSecond(50)
                .messageBurst(50)
                .build();

        try (ChatServer server = new ChatServer(cfg)) {
            server.bind();
            new Thread(server::acceptLoop, "p21b-accept").start();
            int port = server.getPort();

            long dm1Id;
            long dm2Id;
            long grp1Id;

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

                // 1. Direct message receipt state machine: SENT -> DELIVERED -> READ -> MARK_DELIVERED never downgrades
                outAlice.println("{\"id\":\"m1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"Hello Bob\"}");
                dm1Id = readReply(inAlice, "m1").path("messageId").asLong();
                readEvent(inBob, "MESSAGE");

                // Before Bob acknowledges, history shows status = "sent"
                outAlice.println("{\"id\":\"h0\",\"type\":\"HISTORY\",\"conversation\":\"user:bob\",\"limit\":10}");
                JsonNode h0 = readReply(inAlice, "h0");
                assertEquals("sent", h0.path("messages").get(0).path("status").asText());

                // Bob sends MARK_DELIVERED -> Alice gets RECEIPT DELIVERED
                outBob.println("{\"id\":\"md1\",\"type\":\"MARK_DELIVERED\",\"messageIds\":[" + dm1Id + "]}");
                assertTrue(readReply(inBob, "md1").path("ok").asBoolean());
                JsonNode rDel = readEvent(inAlice, "RECEIPT");
                assertEquals("user:bob", rDel.path("conversation").asText());
                assertEquals("DELIVERED", rDel.path("status").asText());
                assertEquals(dm1Id, rDel.path("messageIds").get(0).asLong());

                // Bob sends MARK_READ -> Alice gets RECEIPT READ
                outBob.println("{\"id\":\"mr1\",\"type\":\"MARK_READ\",\"conversation\":\"user:alice\",\"upToMessageId\":" + dm1Id + "}");
                assertTrue(readReply(inBob, "mr1").path("ok").asBoolean());
                JsonNode rRead = readEvent(inAlice, "RECEIPT");
                assertEquals("READ", rRead.path("status").asText());

                // Re-sending MARK_DELIVERED must NOT downgrade READ
                outBob.println("{\"id\":\"md2\",\"type\":\"MARK_DELIVERED\",\"messageIds\":[" + dm1Id + "]}");
                assertTrue(readReply(inBob, "md2").path("ok").asBoolean());
                outAlice.println("{\"id\":\"h1\",\"type\":\"HISTORY\",\"conversation\":\"user:bob\",\"limit\":10}");
                assertEquals("read", readReply(inAlice, "h1").path("messages").get(0).path("status").asText());

                // Charlie cannot MARK_DELIVERED or MARK_READ on Alice/Bob's conversation -> FORBIDDEN / NOT_A_MEMBER
                outCharlie.println("{\"id\":\"badmd\",\"type\":\"MARK_DELIVERED\",\"messageIds\":[" + dm1Id + "]}");
                assertEquals("FORBIDDEN", readReply(inCharlie, "badmd").path("error").asText());

                // 2. Privacy setting: sendReadReceipts = false -> MARK_READ emits DELIVERED, not READ
                outBob.println("{\"id\":\"priv1\",\"type\":\"SET_PRIVACY\",\"sendReadReceipts\":false}");
                assertTrue(readReply(inBob, "priv1").path("ok").asBoolean());

                outAlice.println("{\"id\":\"m2\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"Private msg\"}");
                dm2Id = readReply(inAlice, "m2").path("messageId").asLong();
                readEvent(inBob, "MESSAGE");

                outBob.println("{\"id\":\"mr2\",\"type\":\"MARK_READ\",\"conversation\":\"user:alice\",\"upToMessageId\":" + dm2Id + "}");
                assertTrue(readReply(inBob, "mr2").path("ok").asBoolean());
                JsonNode rPriv = readEvent(inAlice, "RECEIPT");
                assertEquals("DELIVERED", rPriv.path("status").asText());

                // 3. Group receipts & counts (excluding sender & departed members)
                outAlice.println("{\"id\":\"gc\",\"type\":\"GROUP_CREATE\",\"name\":\"team\"}");
                assertTrue(readReply(inAlice, "gc").path("ok").asBoolean());
                outBob.println("{\"id\":\"gj1\",\"type\":\"GROUP_JOIN\",\"name\":\"team\"}");
                assertTrue(readReply(inBob, "gj1").path("ok").asBoolean());
                outCharlie.println("{\"id\":\"gj2\",\"type\":\"GROUP_JOIN\",\"name\":\"team\"}");
                assertTrue(readReply(inCharlie, "gj2").path("ok").asBoolean());

                // Restore Bob's read receipts
                outBob.println("{\"id\":\"priv2\",\"type\":\"SET_PRIVACY\",\"sendReadReceipts\":true}");
                assertTrue(readReply(inBob, "priv2").path("ok").asBoolean());

                outAlice.println("{\"id\":\"gm1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:team\",\"text\":\"Group hello\"}");
                grp1Id = readReply(inAlice, "gm1").path("messageId").asLong();
                readEvent(inBob, "MESSAGE");
                readEvent(inCharlie, "MESSAGE");

                // Bob marks read -> deliveredCount=1, readCount=1, memberCount=2
                outBob.println("{\"id\":\"gmr1\",\"type\":\"MARK_READ\",\"conversation\":\"group:team\",\"upToMessageId\":" + grp1Id + "}");
                assertTrue(readReply(inBob, "gmr1").path("ok").asBoolean());
                JsonNode gr1 = readEvent(inAlice, "RECEIPT");
                assertEquals("group:team", gr1.path("conversation").asText());
                assertEquals(1, gr1.path("deliveredCount").asInt());
                assertEquals(1, gr1.path("readCount").asInt());
                assertEquals(2, gr1.path("memberCount").asInt());

                // Charlie leaves group -> memberCount drops to 1 in history
                outCharlie.println("{\"id\":\"gl\",\"type\":\"GROUP_LEAVE\",\"name\":\"team\"}");
                assertTrue(readReply(inCharlie, "gl").path("ok").asBoolean());
                outAlice.println("{\"id\":\"gh1\",\"type\":\"HISTORY\",\"conversation\":\"group:team\",\"limit\":10}");
                JsonNode gh1 = readReply(inAlice, "gh1");
                assertEquals(1, gh1.path("messages").get(0).path("memberCount").asInt());
                assertEquals(1, gh1.path("messages").get(0).path("readCount").asInt());

                // Non-member Charlie cannot MARK_READ on group:team -> NOT_A_MEMBER
                outCharlie.println("{\"id\":\"badmr\",\"type\":\"MARK_READ\",\"conversation\":\"group:team\",\"upToMessageId\":" + grp1Id + "}");
                assertEquals("NOT_A_MEMBER", readReply(inCharlie, "badmr").path("error").asText());

                // 4. Typing throttle & disconnect clear
                outBob.println("{\"id\":\"t1\",\"type\":\"TYPING\",\"conversation\":\"user:alice\",\"typing\":true}");
                assertTrue(readReply(inBob, "t1").path("ok").asBoolean());
                JsonNode te1 = readEvent(inAlice, "TYPING");
                assertEquals("bob", te1.path("user").asText());
                assertTrue(te1.path("typing").asBoolean());

                // Second typing=true within 2s is dropped silently (reply ok, no second TYPING event)
                outBob.println("{\"id\":\"t2\",\"type\":\"TYPING\",\"conversation\":\"user:alice\",\"typing\":true}");
                assertTrue(readReply(inBob, "t2").path("ok").asBoolean());

                // 5. Reactions: add, idempotency, allowlist rejection, non-member, deleted GONE & cascade
                outBob.println("{\"id\":\"rx1\",\"type\":\"REACT\",\"messageId\":" + grp1Id + ",\"emoji\":\"👍\",\"on\":true}");
                assertTrue(readReply(inBob, "rx1").path("ok").asBoolean());
                JsonNode re1 = readEvent(inAlice, "REACTION");
                assertEquals("👍", re1.path("emoji").asText());
                assertTrue(re1.path("on").asBoolean());

                // Idempotent add
                outBob.println("{\"id\":\"rx2\",\"type\":\"REACT\",\"messageId\":" + grp1Id + ",\"emoji\":\"👍\",\"on\":true}");
                assertTrue(readReply(inBob, "rx2").path("ok").asBoolean());

                // Disallowed emoji -> BAD_REQUEST
                outBob.println("{\"id\":\"rx3\",\"type\":\"REACT\",\"messageId\":" + grp1Id + ",\"emoji\":\"🚀\",\"on\":true}");
                assertEquals("BAD_REQUEST", readReply(inBob, "rx3").path("error").asText());

                // Non-member reaction -> NOT_A_MEMBER
                outCharlie.println("{\"id\":\"rx4\",\"type\":\"REACT\",\"messageId\":" + grp1Id + ",\"emoji\":\"👍\",\"on\":true}");
                assertEquals("NOT_A_MEMBER", readReply(inCharlie, "rx4").path("error").asText());

                // HISTORY includes reactions
                outAlice.println("{\"id\":\"gh2\",\"type\":\"HISTORY\",\"conversation\":\"group:team\",\"limit\":10}");
                JsonNode rxArr = readReply(inAlice, "gh2").path("messages").get(0).path("reactions");
                assertEquals(1, rxArr.size());
                assertEquals("👍", rxArr.get(0).path("emoji").asText());
                assertEquals(1, rxArr.get(0).path("count").asInt());

                // Deleting message removes reactions and subsequent REACT returns GONE
                outAlice.println("{\"id\":\"del1\",\"type\":\"DELETE_MESSAGE\",\"messageId\":" + grp1Id + "}");
                assertTrue(readReply(inAlice, "del1").path("ok").asBoolean());
                outBob.println("{\"id\":\"rx5\",\"type\":\"REACT\",\"messageId\":" + grp1Id + ",\"emoji\":\"❤️\",\"on\":true}");
                assertEquals("GONE", readReply(inBob, "rx5").path("error").asText());

                // Bob disconnects while typing=true -> Alice receives typing=false
                sBob.close();
                JsonNode teStop = readEvent(inAlice, "TYPING");
                assertEquals("bob", teStop.path("user").asText());
                assertFalse(teStop.path("typing").asBoolean());
            }

            // Verify reactions table is empty for deleted grp1Id
            try (Connection conn = DriverManager.getConnection(dbUrl);
                 PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM reactions WHERE message_id = ?")) {
                ps.setLong(1, grp1Id);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(0, rs.getInt(1));
                }
            }

            // 6. Offline message stays "sent" until recipient logs in and sends MARK_DELIVERED
            long offlineId;
            try (Socket sAlice2 = new Socket("127.0.0.1", port);
                 BufferedReader inAlice2 = reader(sAlice2);
                 PrintWriter outAlice2 = writer(sAlice2)) {
                login(outAlice2, inAlice2, "alice");
                outAlice2.println("{\"id\":\"om1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"While offline\"}");
                offlineId = readReply(inAlice2, "om1").path("messageId").asLong();
            }
            try (Socket sBob2 = new Socket("127.0.0.1", port);
                 BufferedReader inBob2 = reader(sBob2);
                 PrintWriter outBob2 = writer(sBob2);
                 Socket sAlice3 = new Socket("127.0.0.1", port);
                 BufferedReader inAlice3 = reader(sAlice3);
                 PrintWriter outAlice3 = writer(sAlice3)) {
                login(outAlice3, inAlice3, "alice");
                login(outBob2, inBob2, "bob");
                readEvent(inBob2, "MESSAGE");

                // Still "sent" before Bob acks!
                outAlice3.println("{\"id\":\"oh1\",\"type\":\"HISTORY\",\"conversation\":\"user:bob\",\"limit\":10}");
                JsonNode oh1 = readReply(inAlice3, "oh1").path("messages");
                assertEquals("sent", oh1.get(oh1.size() - 1).path("status").asText());

                // Bob acks -> Alice receives DELIVERED
                outBob2.println("{\"id\":\"omd\",\"type\":\"MARK_DELIVERED\",\"messageIds\":[" + offlineId + "]}");
                assertTrue(readReply(inBob2, "omd").path("ok").asBoolean());
                JsonNode rec = readEvent(inAlice3, "RECEIPT");
                assertEquals("DELIVERED", rec.path("status").asText());
            }
        }
    }

    @Test
    void receiptRequestsHaveDedicatedRateLimitBucket() throws Exception {
        String dbUrl = "jdbc:sqlite:" + tempDir.resolve("p21b-rate.db");
        Config cfg = Config.builder(0, dbUrl, "", "", 30).build();
        try (ChatServer server = new ChatServer(cfg)) {
            server.bind();
            new Thread(server::acceptLoop, "p21b-rate-accept").start();
            try (Socket s = new Socket("127.0.0.1", server.getPort());
                 BufferedReader in = reader(s);
                 PrintWriter out = writer(s)) {
                registerAndLogin(out, in, "alice");
                boolean hitRateLimit = false;
                for (int i = 1; i <= 25; i++) {
                    out.println("{\"id\":\"md" + i + "\",\"type\":\"MARK_DELIVERED\",\"messageIds\":[999]}");
                    JsonNode r = readReply(in, "md" + i);
                    if (!r.path("ok").asBoolean() && "RATE_LIMITED".equals(r.path("error").asText())) {
                        hitRateLimit = true;
                        assertTrue(r.path("retryAfterSeconds").asInt() >= 1);
                        break;
                    }
                }
                assertTrue(hitRateLimit, "Expected receipt rate limit after >20 requests");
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

    private static BufferedReader reader(Socket s) throws IOException {
        return new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
    }

    private static PrintWriter writer(Socket s) throws IOException {
        return new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);
    }
}
