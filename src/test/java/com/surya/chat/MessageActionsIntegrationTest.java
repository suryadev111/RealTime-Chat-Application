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
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessageActionsIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir(cleanup = CleanupMode.NEVER)
    Path tempDir;

    private static final class MutableClock extends Clock {
        private final AtomicLong millis = new AtomicLong(1_000_000L);

        @Override
        public ZoneId getZone() { return ZoneId.of("UTC"); }

        @Override
        public Clock withZone(ZoneId zone) { return this; }

        @Override
        public Instant instant() { return Instant.ofEpochMilli(millis.get()); }
    }

    @Test
    void replyEditDeleteDirectAndGroupAndOfflineAndDbCleanup() throws Exception {
        String dbUrl = "jdbc:sqlite:" + tempDir.resolve("msg-actions.db");
        Config cfg = Config.builder(0, dbUrl, "", "", 2)
                .messageRatePerSecond(50)
                .messageBurst(50)
                .build();

        try (ChatServer server = new ChatServer(cfg)) {
            server.bind();
            new Thread(server::acceptLoop, "msg-actions-accept").start();
            int port = server.getPort();

            long dm1Id;
            long dm2Id;
            long grp1Id;

            try (Socket sAlice = new Socket("127.0.0.1", port);
                 BufferedReader inAlice = reader(sAlice);
                 PrintWriter outAlice = writer(sAlice);
                 Socket sBob = new Socket("127.0.0.1", port);
                 BufferedReader inBob = reader(sBob);
                 PrintWriter outBob = writer(sBob)) {

                handshake(outAlice, inAlice);
                handshake(outBob, inBob);

                // Register & login alice & bob
                outAlice.println("{\"id\":\"r1\",\"type\":\"REGISTER\",\"username\":\"alice\",\"password\":\"pass1234\"}");
                assertTrue(readReply(inAlice, "r1").path("ok").asBoolean());
                outAlice.println("{\"id\":\"la\",\"type\":\"LOGIN\",\"username\":\"alice\",\"password\":\"pass1234\"}");
                assertTrue(readReply(inAlice, "la").path("ok").asBoolean());

                outBob.println("{\"id\":\"r2\",\"type\":\"REGISTER\",\"username\":\"bob\",\"password\":\"pass1234\"}");
                assertTrue(readReply(inBob, "r2").path("ok").asBoolean());
                outBob.println("{\"id\":\"lb\",\"type\":\"LOGIN\",\"username\":\"bob\",\"password\":\"pass1234\"}");
                assertTrue(readReply(inBob, "lb").path("ok").asBoolean());

                // Alice sends DM1 to Bob
                outAlice.println("{\"id\":\"m1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"Hello Bob\"}");
                JsonNode m1Reply = readReply(inAlice, "m1");
                assertTrue(m1Reply.path("ok").asBoolean());
                dm1Id = m1Reply.path("messageId").asLong();

                JsonNode bobDm1 = readEvent(inBob, "MESSAGE");
                assertEquals(dm1Id, bobDm1.path("messageId").asLong());
                assertEquals("Hello Bob", bobDm1.path("text").asText());

                // Bob replies to DM1
                outBob.println("{\"id\":\"m2\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:alice\",\"text\":\"Hi Alice\",\"replyTo\":" + dm1Id + "}");
                JsonNode m2Reply = readReply(inBob, "m2");
                assertTrue(m2Reply.path("ok").asBoolean());
                dm2Id = m2Reply.path("messageId").asLong();

                JsonNode aliceDm2 = readEvent(inAlice, "MESSAGE");
                assertEquals(dm2Id, aliceDm2.path("messageId").asLong());
                assertEquals(dm1Id, aliceDm2.path("replyTo").path("messageId").asLong());
                assertEquals("alice", aliceDm2.path("replyTo").path("from").asText());
                assertEquals("Hello Bob", aliceDm2.path("replyTo").path("preview").asText());
                assertFalse(aliceDm2.path("replyTo").path("deleted").asBoolean());

                // Bob tries to edit Alice's message -> NOT_OWNER
                outBob.println("{\"id\":\"e1\",\"type\":\"EDIT_MESSAGE\",\"messageId\":" + dm1Id + ",\"text\":\"Hacked\"}");
                JsonNode e1Reply = readReply(inBob, "e1");
                assertFalse(e1Reply.path("ok").asBoolean());
                assertEquals("NOT_OWNER", e1Reply.path("error").asText());

                // Alice edits DM1 with blank text -> BAD_REQUEST
                outAlice.println("{\"id\":\"e2\",\"type\":\"EDIT_MESSAGE\",\"messageId\":" + dm1Id + ",\"text\":\"   \"}");
                JsonNode e2Reply = readReply(inAlice, "e2");
                assertFalse(e2Reply.path("ok").asBoolean());
                assertEquals("BAD_REQUEST", e2Reply.path("error").asText());

                // Alice edits DM1 with valid text -> ok + MESSAGE_EDITED to Bob
                outAlice.println("{\"id\":\"e3\",\"type\":\"EDIT_MESSAGE\",\"messageId\":" + dm1Id + ",\"text\":\"Hello Bob (edited)\"}");
                assertTrue(readReply(inAlice, "e3").path("ok").asBoolean());

                JsonNode bobEdited = readEvent(inBob, "MESSAGE_EDITED");
                assertEquals(dm1Id, bobEdited.path("messageId").asLong());
                assertEquals("Hello Bob (edited)", bobEdited.path("text").asText());
                assertEquals("user:alice", bobEdited.path("conversation").asText());

                // Create group 'team' with alice and bob
                outAlice.println("{\"id\":\"g1\",\"type\":\"GROUP_CREATE\",\"name\":\"team\"}");
                assertTrue(readReply(inAlice, "g1").path("ok").asBoolean());
                outBob.println("{\"id\":\"g2\",\"type\":\"GROUP_JOIN\",\"name\":\"team\"}");
                assertTrue(readReply(inBob, "g2").path("ok").asBoolean());

                // Alice tries to reply in group:team to DM1 (different conversation) -> FORBIDDEN
                outAlice.println("{\"id\":\"m3\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:team\",\"text\":\"cross\",\"replyTo\":" + dm1Id + "}");
                JsonNode m3Reply = readReply(inAlice, "m3");
                assertFalse(m3Reply.path("ok").asBoolean());
                assertEquals("FORBIDDEN", m3Reply.path("error").asText());

                // Alice replies to nonexistent message -> NOT_FOUND
                outAlice.println("{\"id\":\"m4\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:team\",\"text\":\"missing\",\"replyTo\":999999}");
                JsonNode m4Reply = readReply(inAlice, "m4");
                assertFalse(m4Reply.path("ok").asBoolean());
                assertEquals("NOT_FOUND", m4Reply.path("error").asText());

                // Alice sends group message
                outAlice.println("{\"id\":\"m5\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:team\",\"text\":\"Team msg\"}");
                JsonNode m5Reply = readReply(inAlice, "m5");
                assertTrue(m5Reply.path("ok").asBoolean());
                grp1Id = m5Reply.path("messageId").asLong();
                readEvent(inBob, "MESSAGE");

                // Bob tries to delete Alice's group message -> NOT_OWNER
                outBob.println("{\"id\":\"d1\",\"type\":\"DELETE_MESSAGE\",\"messageId\":" + grp1Id + "}");
                JsonNode d1Reply = readReply(inBob, "d1");
                assertFalse(d1Reply.path("ok").asBoolean());
                assertEquals("NOT_OWNER", d1Reply.path("error").asText());

                // Alice deletes DM1 -> ok + MESSAGE_DELETED to Bob
                outAlice.println("{\"id\":\"d2\",\"type\":\"DELETE_MESSAGE\",\"messageId\":" + dm1Id + "}");
                assertTrue(readReply(inAlice, "d2").path("ok").asBoolean());
                JsonNode bobDeleted = readEvent(inBob, "MESSAGE_DELETED");
                assertEquals(dm1Id, bobDeleted.path("messageId").asLong());

                // Alice edits deleted DM1 -> GONE
                outAlice.println("{\"id\":\"e4\",\"type\":\"EDIT_MESSAGE\",\"messageId\":" + dm1Id + ",\"text\":\"too late\"}");
                assertEquals("GONE", readReply(inAlice, "e4").path("error").asText());

                // Alice deletes deleted DM1 again -> GONE
                outAlice.println("{\"id\":\"d3\",\"type\":\"DELETE_MESSAGE\",\"messageId\":" + dm1Id + "}");
                assertEquals("GONE", readReply(inAlice, "d3").path("error").asText());

                // Bob replies to deleted DM1 -> allowed and keeps replyTo with deleted: true
                outBob.println("{\"id\":\"m6\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:alice\",\"text\":\"Replying to deleted\",\"replyTo\":" + dm1Id + "}");
                JsonNode m6Reply = readReply(inBob, "m6");
                assertTrue(m6Reply.path("ok").asBoolean());
                JsonNode aliceM6 = readEvent(inAlice, "MESSAGE");
                assertTrue(aliceM6.path("replyTo").path("deleted").asBoolean());
            }

            // Verify soft-deleted content cleared in DB
            try (Connection conn = DriverManager.getConnection(dbUrl);
                 PreparedStatement ps = conn.prepareStatement("SELECT content, deleted_at FROM messages WHERE id = ?")) {
                ps.setLong(1, dm1Id);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals("", rs.getString("content"));
                    assertNotNull(rs.getObject("deleted_at"));
                }
            }

            // Offline recipient charlie joins group later or bob reconnects and reads history -> sees final state
            try (Socket sBob2 = new Socket("127.0.0.1", port);
                 BufferedReader inBob2 = reader(sBob2);
                 PrintWriter outBob2 = writer(sBob2)) {
                handshake(outBob2, inBob2);
                outBob2.println("{\"id\":\"l1\",\"type\":\"LOGIN\",\"username\":\"bob\",\"password\":\"pass1234\"}");
                assertTrue(readReply(inBob2, "l1").path("ok").asBoolean());

                outBob2.println("{\"id\":\"h1\",\"type\":\"HISTORY\",\"conversation\":\"user:alice\",\"limit\":50}");
                JsonNode h1 = readReply(inBob2, "h1");
                assertTrue(h1.path("ok").asBoolean());
                JsonNode msgs = h1.path("messages");
                assertEquals(3, msgs.size());
                assertTrue(msgs.get(0).path("deleted").asBoolean());
                assertTrue(msgs.get(0).path("text").isNull() || msgs.get(0).path("text").isMissingNode());
                assertEquals(dm1Id, msgs.get(1).path("replyTo").path("messageId").asLong());
                assertTrue(msgs.get(1).path("replyTo").path("deleted").asBoolean());
                assertEquals(dm2Id, msgs.get(1).path("messageId").asLong());

                // Alice sends while Bob is offline, edits it while Bob is offline, then Bob reconnects
            }

            // Offline edit before Bob reconnects
            try (Socket sAlice2 = new Socket("127.0.0.1", port);
                 BufferedReader inAlice2 = reader(sAlice2);
                 PrintWriter outAlice2 = writer(sAlice2)) {
                handshake(outAlice2, inAlice2);
                outAlice2.println("{\"id\":\"l2\",\"type\":\"LOGIN\",\"username\":\"alice\",\"password\":\"pass1234\"}");
                assertTrue(readReply(inAlice2, "l2").path("ok").asBoolean());

                outAlice2.println("{\"id\":\"m7\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"Offline draft\"}");
                long m7Id = readReply(inAlice2, "m7").path("messageId").asLong();
                outAlice2.println("{\"id\":\"e5\",\"type\":\"EDIT_MESSAGE\",\"messageId\":" + m7Id + ",\"text\":\"Offline final\"}");
                assertTrue(readReply(inAlice2, "e5").path("ok").asBoolean());
            }

            try (Socket sBob3 = new Socket("127.0.0.1", port);
                 BufferedReader inBob3 = reader(sBob3);
                 PrintWriter outBob3 = writer(sBob3)) {
                handshake(outBob3, inBob3);
                outBob3.println("{\"id\":\"l3\",\"type\":\"LOGIN\",\"username\":\"bob\",\"password\":\"pass1234\"}");
                assertTrue(readReply(inBob3, "l3").path("ok").asBoolean());
                JsonNode offlineMsg = readEvent(inBob3, "MESSAGE");
                assertEquals("Offline final", offlineMsg.path("text").asText());
                assertTrue(offlineMsg.path("edited").asBoolean());
            }
        }
    }

    @Test
    void editAndDeleteCountAgainstMessageRateLimit() throws Exception {
        MutableClock clock = new MutableClock();
        String dbUrl = "jdbc:sqlite:" + tempDir.resolve("msg-rate.db");
        Config cfg = Config.builder(0, dbUrl, "", "", 30)
                .messageRatePerSecond(1)
                .messageBurst(2)
                .build();

        try (ChatServer server = new ChatServer(cfg, clock)) {
            server.bind();
            new Thread(server::acceptLoop, "msg-rate-accept").start();
            int port = server.getPort();

            try (Socket s = new Socket("127.0.0.1", port);
                 BufferedReader in = reader(s);
                 PrintWriter out = writer(s)) {
                handshake(out, in);
                out.println("{\"id\":\"r1\",\"type\":\"REGISTER\",\"username\":\"alice\",\"password\":\"pass1234\"}");
                assertTrue(readReply(in, "r1").path("ok").asBoolean());
                out.println("{\"id\":\"l1\",\"type\":\"LOGIN\",\"username\":\"alice\",\"password\":\"pass1234\"}");
                assertTrue(readReply(in, "l1").path("ok").asBoolean());
                out.println("{\"id\":\"g1\",\"type\":\"GROUP_CREATE\",\"name\":\"room\"}");
                assertTrue(readReply(in, "g1").path("ok").asBoolean());

                // Token 1: SEND_MESSAGE
                out.println("{\"id\":\"m1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:room\",\"text\":\"one\"}");
                long msgId = readReply(in, "m1").path("messageId").asLong();

                // Token 2: EDIT_MESSAGE
                out.println("{\"id\":\"e1\",\"type\":\"EDIT_MESSAGE\",\"messageId\":" + msgId + ",\"text\":\"two\"}");
                assertTrue(readReply(in, "e1").path("ok").asBoolean());

                // Token 3 (burst exhausted): DELETE_MESSAGE -> RATE_LIMITED
                out.println("{\"id\":\"d1\",\"type\":\"DELETE_MESSAGE\",\"messageId\":" + msgId + "}");
                JsonNode d1 = readReply(in, "d1");
                assertFalse(d1.path("ok").asBoolean());
                assertEquals("RATE_LIMITED", d1.path("error").asText());
                assertTrue(d1.path("retryAfterSeconds").asInt() >= 1);
            }
        }
    }

    private static void handshake(PrintWriter out, BufferedReader in) throws IOException {
        out.println("{\"id\":\"h\",\"type\":\"HELLO\",\"protocol\":2,\"client\":\"test\"}");
        assertTrue(readReply(in, "h").path("ok").asBoolean());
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
