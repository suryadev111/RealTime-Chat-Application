package com.surya.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.util.Config;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
import java.sql.SQLException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatServerIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    private ChatServer server;
    private Thread serverThread;

    @BeforeEach
    void setUp() throws SQLException, IOException {
        String dbUrl = "jdbc:sqlite:" + tempDir.resolve("integration.db");
        server = new ChatServer(Config.of(0, dbUrl, "", "", 1));
        server.bind();
        serverThread = new Thread(server::acceptLoop, "test-accept-loop");
        serverThread.start();
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void handshakeFailureRejectsNonHelloAndWrongProtocol() throws Exception {
        int port = server.getPort();

        try (Socket s = new Socket("127.0.0.1", port);
             BufferedReader in = reader(s);
             PrintWriter out = writer(s)) {
            out.println("{\"id\":\"1\",\"type\":\"LOGIN\",\"username\":\"alice\",\"password\":\"pass\"}");
            JsonNode reply = MAPPER.readTree(in.readLine());
            assertFalse(reply.path("ok").asBoolean());
            assertEquals("UNSUPPORTED_PROTOCOL", reply.path("error").asText());
            assertNull(in.readLine());
        }

        try (Socket s = new Socket("127.0.0.1", port);
             BufferedReader in = reader(s);
             PrintWriter out = writer(s)) {
            out.println("{\"id\":\"1\",\"type\":\"HELLO\",\"protocol\":1,\"client\":\"javafx\"}");
            JsonNode reply = MAPPER.readTree(in.readLine());
            assertFalse(reply.path("ok").asBoolean());
            assertEquals("UNSUPPORTED_PROTOCOL", reply.path("error").asText());
            assertNull(in.readLine());
        }
    }

    @Test
    void endToEndMessagingOfflineDeliveryHistoryGroupsAndIdCorrelation() throws Exception {
        int port = server.getPort();

        try (Socket s1 = new Socket("127.0.0.1", port);
             BufferedReader in1 = reader(s1);
             PrintWriter out1 = writer(s1)) {

            handshake(out1, in1, "h1");

            // Register alice and bob, then login as alice
            out1.println("{\"id\":\"reg1\",\"type\":\"REGISTER\",\"username\":\"alice\",\"password\":\"pass1234\"}");
            JsonNode regAlice = MAPPER.readTree(in1.readLine());
            assertTrue(regAlice.path("ok").asBoolean());
            assertEquals("reg1", regAlice.path("id").asText());
            assertEquals("alice", regAlice.path("username").asText());

            out1.println("{\"id\":\"reg2\",\"type\":\"REGISTER\",\"username\":\"bob\",\"password\":\"pass1234\"}");
            JsonNode regBob = MAPPER.readTree(in1.readLine());
            assertTrue(regBob.path("ok").asBoolean());
            assertEquals("bob", regBob.path("username").asText());

            out1.println("{\"id\":\"log1\",\"type\":\"LOGIN\",\"username\":\"alice\",\"password\":\"pass1234\"}");
            JsonNode loginAlice = MAPPER.readTree(in1.readLine());
            assertTrue(loginAlice.path("ok").asBoolean());
            assertEquals("alice", loginAlice.path("username").asText());

            // Wrong password rejected
            try (Socket badPw = new Socket("127.0.0.1", port);
                 BufferedReader badIn = reader(badPw);
                 PrintWriter badOut = writer(badPw)) {
                handshake(badOut, badIn, "hbad");
                badOut.println("{\"id\":\"bad1\",\"type\":\"LOGIN\",\"username\":\"alice\",\"password\":\"wrong\"}");
                JsonNode badReply = MAPPER.readTree(badIn.readLine());
                assertFalse(badReply.path("ok").asBoolean());
                assertEquals("INVALID_CREDENTIALS", badReply.path("error").asText());
            }

            // Duplicate login rejected
            try (Socket dup = new Socket("127.0.0.1", port);
                 BufferedReader dupIn = reader(dup);
                 PrintWriter dupOut = writer(dup)) {
                handshake(dupOut, dupIn, "hdup");
                dupOut.println("{\"id\":\"dup1\",\"type\":\"LOGIN\",\"username\":\"alice\",\"password\":\"pass1234\"}");
                JsonNode dupReply = MAPPER.readTree(dupIn.readLine());
                assertFalse(dupReply.path("ok").asBoolean());
                assertEquals("ALREADY_LOGGED_IN", dupReply.path("error").asText());
            }

            // Send offline message to bob
            String cMsgId = UUID.randomUUID().toString();
            out1.println("{\"id\":\"m1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"offline hello\",\"clientMsgId\":\"" + cMsgId + "\"}");
            JsonNode sendReply = MAPPER.readTree(in1.readLine());
            assertTrue(sendReply.path("ok").asBoolean());
            assertEquals("m1", sendReply.path("id").asText());
            long msgId1 = sendReply.path("messageId").asLong();
            assertTrue(msgId1 > 0);

            // Idempotent resend with same clientMsgId returns same messageId
            out1.println("{\"id\":\"m1b\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"offline hello\",\"clientMsgId\":\"" + cMsgId + "\"}");
            JsonNode sendDupReply = MAPPER.readTree(in1.readLine());
            assertTrue(sendDupReply.path("ok").asBoolean());
            assertEquals(msgId1, sendDupReply.path("messageId").asLong());

            // Bob logs in and receives offline message
            try (Socket s2 = new Socket("127.0.0.1", port);
                 BufferedReader in2 = reader(s2);
                 PrintWriter out2 = writer(s2)) {
                handshake(out2, in2, "h2");
                out2.println("{\"id\":\"l2\",\"type\":\"LOGIN\",\"username\":\"bob\",\"password\":\"pass1234\"}");
                JsonNode loginBob = MAPPER.readTree(in2.readLine());
                assertTrue(loginBob.path("ok").asBoolean());
                assertEquals("bob", loginBob.path("username").asText());

                JsonNode offlineEvt = MAPPER.readTree(in2.readLine());
                assertEquals("MESSAGE", offlineEvt.path("event").asText());
                assertEquals("user:alice", offlineEvt.path("conversation").asText());
                assertEquals("alice", offlineEvt.path("from").asText());
                assertEquals("offline hello", offlineEvt.path("text").asText());

                // Alice receives bob ONLINE status
                JsonNode statusOn = MAPPER.readTree(in1.readLine());
                assertEquals("STATUS", statusOn.path("event").asText());
                assertEquals("bob", statusOn.path("user").asText());
                assertTrue(statusOn.path("online").asBoolean());

                // Bob sends live message back to Alice
                out2.println("{\"id\":\"m2\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:alice\",\"text\":\"live reply\",\"clientMsgId\":\"" + UUID.randomUUID() + "\"}");
                assertTrue(MAPPER.readTree(in2.readLine()).path("ok").asBoolean());
                JsonNode liveToAlice = MAPPER.readTree(in1.readLine());
                assertEquals("MESSAGE", liveToAlice.path("event").asText());
                assertEquals("user:bob", liveToAlice.path("conversation").asText());
                assertEquals("live reply", liveToAlice.path("text").asText());

                // History check (single reply, oldest first)
                out1.println("{\"id\":\"hist1\",\"type\":\"HISTORY\",\"conversation\":\"user:bob\",\"limit\":10}");
                JsonNode histReply = MAPPER.readTree(in1.readLine());
                assertTrue(histReply.path("ok").asBoolean());
                assertEquals(2, histReply.path("messages").size());
                assertEquals("offline hello", histReply.path("messages").get(0).path("text").asText());
                assertEquals("live reply", histReply.path("messages").get(1).path("text").asText());

                // Request-id matching for sequential pipelined requests
                out1.println("{\"id\":\"req-a\",\"type\":\"USERS\"}");
                out1.println("{\"id\":\"req-b\",\"type\":\"ALL_USERS\"}");
                JsonNode rA = MAPPER.readTree(in1.readLine());
                JsonNode rB = MAPPER.readTree(in1.readLine());
                assertEquals("req-a", rA.path("id").asText());
                assertEquals("req-b", rB.path("id").asText());
                assertEquals(2, rA.path("users").size());

                // Group flow + NOT_A_MEMBER error
                out1.println("{\"id\":\"gc1\",\"type\":\"GROUP_CREATE\",\"name\":\"devs\"}");
                assertTrue(MAPPER.readTree(in1.readLine()).path("ok").asBoolean());

                // Bob is not a member yet -> NOT_A_MEMBER
                out2.println("{\"id\":\"gm0\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:devs\",\"text\":\"hi\",\"clientMsgId\":\"" + UUID.randomUUID() + "\"}");
                JsonNode notMember = MAPPER.readTree(in2.readLine());
                assertFalse(notMember.path("ok").asBoolean());
                assertEquals("NOT_A_MEMBER", notMember.path("error").asText());

                out2.println("{\"id\":\"gj1\",\"type\":\"GROUP_JOIN\",\"name\":\"devs\"}");
                assertTrue(MAPPER.readTree(in2.readLine()).path("ok").asBoolean());
                JsonNode joinEvt = MAPPER.readTree(in1.readLine());
                assertEquals("GROUP_UPDATE", joinEvt.path("event").asText());
                assertEquals("MEMBER_ADDED", joinEvt.path("kind").asText());

                out2.println("{\"id\":\"gs1\",\"type\":\"GROUPS\"}");
                JsonNode bobGroups = MAPPER.readTree(in2.readLine());
                assertEquals("devs", bobGroups.path("groups").get(0).asText());

                out1.println("{\"id\":\"gm1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:devs\",\"text\":\"welcome\",\"clientMsgId\":\"" + UUID.randomUUID() + "\"}");
                assertTrue(MAPPER.readTree(in1.readLine()).path("ok").asBoolean());
                JsonNode grpEvt = MAPPER.readTree(in2.readLine());
                assertEquals("MESSAGE", grpEvt.path("event").asText());
                assertEquals("group:devs", grpEvt.path("conversation").asText());
                assertEquals("alice", grpEvt.path("from").asText());
                assertEquals("welcome", grpEvt.path("text").asText());

                out2.println("{\"id\":\"gl1\",\"type\":\"GROUP_LEAVE\",\"name\":\"devs\"}");
                assertTrue(MAPPER.readTree(in2.readLine()).path("ok").asBoolean());
                JsonNode leaveEvt = MAPPER.readTree(in1.readLine());
                assertEquals("GROUP_UPDATE", leaveEvt.path("event").asText());
                assertEquals("MEMBER_LEFT", leaveEvt.path("kind").asText());
            }

            // Abrupt or clean disconnect broadcasts OFFLINE
            JsonNode statusOff = MAPPER.readTree(in1.readLine());
            assertEquals("STATUS", statusOff.path("event").asText());
            assertEquals("bob", statusOff.path("user").asText());
            assertFalse(statusOff.path("online").asBoolean());
        }
    }

    private static void handshake(PrintWriter out, BufferedReader in, String id) throws IOException {
        out.println("{\"id\":\"" + id + "\",\"type\":\"HELLO\",\"protocol\":2,\"client\":\"test\"}");
        JsonNode reply = MAPPER.readTree(in.readLine());
        assertTrue(reply.path("ok").asBoolean());
        assertEquals(id, reply.path("id").asText());
        assertEquals(2, reply.path("protocol").asInt());
    }

    private static BufferedReader reader(Socket socket) throws IOException {
        return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    }

    private static PrintWriter writer(Socket socket) throws IOException {
        return new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
    }
}
