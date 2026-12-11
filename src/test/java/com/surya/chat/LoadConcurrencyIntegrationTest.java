package com.surya.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.db.Database;
import com.surya.chat.util.Config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 100-client concurrent load test over TLS (with MySQL 8 when available, SQLite fallback).
 */
class LoadConcurrencyIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int CLIENT_COUNT = 100;
    private static final int GROUP_COUNT = 5; // 5 groups of 20 members each
    private static final int MESSAGES_PER_CLIENT = 20; // 10 DM + 10 group = 2,000 total
    private static final String KEYSTORE_PASS = "changeit";

    @TempDir
    Path tempDir;

    private static final class LoadClient implements AutoCloseable {
        final int index;
        final String username;
        final String pairUsername;
        final String groupName;
        final SSLContext sslContext;
        final int tlsPort;

        SSLSocket socket;
        BufferedReader in;
        PrintWriter out;
        Thread readerThread;
        String token;

        final Map<String, BlockingQueue<JsonNode>> replies = new ConcurrentHashMap<>();
        final List<JsonNode> receivedMessages = Collections.synchronizedList(new ArrayList<>());
        final Set<Long> receivedMessageIds = ConcurrentHashMap.newKeySet();
        final AtomicInteger idSeq = new AtomicInteger(1);
        volatile boolean running = true;

        LoadClient(int index, SSLContext sslContext, int tlsPort) {
            this.index = index;
            this.username = String.format("loaduser_%03d", index);
            int pairIndex = (index % 2 == 0) ? index + 1 : index - 1;
            this.pairUsername = String.format("loaduser_%03d", pairIndex);
            this.groupName = "loadgrp_" + (index / (CLIENT_COUNT / GROUP_COUNT));
            this.sslContext = sslContext;
            this.tlsPort = tlsPort;
        }

        void connectAndHello(Map<String, Long> sendStartNanos, List<Long> receiveLatenciesNanos) throws IOException {
            SSLSocket s = (SSLSocket) sslContext.getSocketFactory().createSocket("127.0.0.1", tlsPort);
            SSLParameters params = s.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");
            s.setSSLParameters(params);
            s.startHandshake();
            this.socket = s;
            this.in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            this.out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);
            this.running = true;

            this.readerThread = new Thread(() -> {
                try {
                    String line;
                    while (running && (line = in.readLine()) != null) {
                        JsonNode node = MAPPER.readTree(line);
                        if (node.has("id") && !node.get("id").isNull()) {
                            String id = node.get("id").asText();
                            replies.computeIfAbsent(id, k -> new LinkedBlockingQueue<>()).offer(node);
                        } else if ("MESSAGE".equals(node.path("event").asText())) {
                            long nowNanos = System.nanoTime();
                            receivedMessages.add(node);
                            long msgId = node.path("messageId").asLong();
                            if (msgId > 0) {
                                receivedMessageIds.add(msgId);
                            }
                            String msgText = node.path("text").asText("");
                            int pipeIdx = msgText.lastIndexOf('|');
                            if (pipeIdx > 0) {
                                try {
                                    long sentNanos = Long.parseLong(msgText.substring(pipeIdx + 1));
                                    receiveLatenciesNanos.add(nowNanos - sentNanos);
                                } catch (NumberFormatException ignored) {
                                }
                            }
                        }
                    }
                } catch (IOException ignored) {
                }
            }, "load-reader-" + index);
            this.readerThread.setDaemon(true);
            this.readerThread.start();

            JsonNode hello = request("{\"id\":\"" + nextId() + "\",\"type\":\"HELLO\",\"protocol\":2,\"client\":\"load\"}");
            assertTrue(hello.path("ok").asBoolean(), "HELLO failed for " + username + ": " + hello);
        }

        String nextId() {
            return "c" + index + "-" + idSeq.getAndIncrement();
        }

        JsonNode request(String json) throws IOException {
            try {
                JsonNode parsed = MAPPER.readTree(json);
                String id = parsed.get("id").asText();
                BlockingQueue<JsonNode> q = replies.computeIfAbsent(id, k -> new LinkedBlockingQueue<>());
                synchronized (out) {
                    out.println(json);
                }
                JsonNode reply = q.poll(20, TimeUnit.SECONDS);
                replies.remove(id);
                if (reply == null) {
                    throw new IOException("Timed out waiting for reply to " + id);
                }
                return reply;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted waiting for reply", e);
            }
        }

        void reconnectAndResume(Map<String, Long> sendStartNanos, List<Long> receiveLatenciesNanos) throws IOException {
            closeSocketOnly();
            connectAndHello(sendStartNanos, receiveLatenciesNanos);
            JsonNode res = request("{\"id\":\"" + nextId() + "\",\"type\":\"RESUME\",\"token\":\"" + token + "\"}");
            assertTrue(res.path("ok").asBoolean(), "RESUME failed for " + username + ": " + res);
        }

        void closeSocketOnly() {
            running = false;
            if (socket != null) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
            }
            if (readerThread != null) {
                try {
                    readerThread.join(2000);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        @Override
        public void close() {
            closeSocketOnly();
        }
    }

    @Test
    void hundredConcurrentClientsLoadAndConcurrencyTest() throws Exception {
        // Generate TLS cert
        Path serverKs = tempDir.resolve("load-server.p12");
        Path serverCrt = tempDir.resolve("load-server.crt");
        generateCert(serverKs, serverCrt);
        SSLContext sslContext = trustContextForCert(serverCrt);

        // Prefer MySQL 8 temp database if available, else SQLite
        String mysqlAdminUrl = null;
        String mysqlTestDb = null;
        String dbUrl;
        String dbUser = "";
        String dbPass = "";
        boolean usingMysql = false;
        try {
            Config base = Config.load();
            if (!base.getDbUrl().startsWith("jdbc:sqlite:")) {
                mysqlTestDb = "chat_app_load_test_" + System.currentTimeMillis();
                mysqlAdminUrl = base.getDbUrl().substring(0, base.getDbUrl().indexOf("/chat_app"))
                        + "/?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
                try (Connection c = DriverManager.getConnection(mysqlAdminUrl, base.getDbUser(), base.getDbPassword());
                     Statement st = c.createStatement()) {
                    st.execute("CREATE DATABASE " + mysqlTestDb + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
                }
                dbUrl = base.getDbUrl().replace("/chat_app", "/" + mysqlTestDb);
                dbUser = base.getDbUser();
                dbPass = base.getDbPassword();
                usingMysql = true;
            } else {
                dbUrl = "jdbc:sqlite:" + tempDir.resolve("load.db");
            }
        } catch (Exception e) {
            dbUrl = "jdbc:sqlite:" + tempDir.resolve("load.db");
            mysqlTestDb = null;
        }

        List<String> severeLogs = Collections.synchronizedList(new ArrayList<>());
        Logger rootLogger = Logger.getLogger("com.surya.chat");
        Handler errorCapture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel().intValue() >= Level.SEVERE.intValue()) {
                    severeLogs.add(record.getLoggerName() + ": " + record.getMessage());
                }
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        rootLogger.addHandler(errorCapture);

        Config cfg = Config.builder(0, dbUrl, dbUser, dbPass, 16)
                .tls(true, true, 0, serverKs.toString(), KEYSTORE_PASS, "TLSv1.3", "TLSv1.2")
                .maxConnectionsPerAddress(200)
                .maxUnauthenticatedPerAddress(200)
                .registerAddressMaxPerHour(500)
                .messageRatePerSecond(50)
                .messageBurst(50)
                .fileUploadRatePerMinute(50)
                .fileHttpPort(0)
                .fileStorageDir(tempDir.resolve("att").toString())
                .build();

        ThreadMXBean threadMx = ManagementFactory.getThreadMXBean();
        System.gc();
        long heapBeforeBytes = usedHeapBytes();

        List<LoadClient> clients = new ArrayList<>(CLIENT_COUNT);
        try (ChatServer server = new ChatServer(cfg)) {
            server.bind();
            Thread acceptThread = new Thread(server::acceptLoop, "load-accept");
            acceptThread.setDaemon(true);
            acceptThread.start();

            int tlsPort = server.getTlsPort();
            int httpPort = server.getFileHttpPort();

            // Wait briefly for baseline settle, then record baseline thread count
            int baselineThreads = threadMx.getThreadCount();
            AtomicInteger peakThreads = new AtomicInteger(baselineThreads);
            AtomicInteger peakPoolActive = new AtomicInteger(0);

            Map<String, Long> sendStartNanos = new ConcurrentHashMap<>();
            List<Long> sendAckLatenciesNanos = Collections.synchronizedList(new ArrayList<>(2500));
            List<Long> receiveLatenciesNanos = Collections.synchronizedList(new ArrayList<>(25000));

            // 1. Connect, register, and login 100 clients concurrently
            ExecutorService setupPool = Executors.newFixedThreadPool(20);
            for (int i = 0; i < CLIENT_COUNT; i++) {
                clients.add(new LoadClient(i, sslContext, tlsPort));
            }
            List<Future<?>> loginFutures = new ArrayList<>();
            for (LoadClient c : clients) {
                loginFutures.add(setupPool.submit(() -> {
                    c.connectAndHello(sendStartNanos, receiveLatenciesNanos);
                    JsonNode reg = c.request("{\"id\":\"" + c.nextId() + "\",\"type\":\"REGISTER\",\"username\":\""
                            + c.username + "\",\"password\":\"LoadPass123!\"}");
                    assertTrue(reg.path("ok").asBoolean(), "REGISTER failed for " + c.username + ": " + reg);
                    JsonNode login = c.request("{\"id\":\"" + c.nextId() + "\",\"type\":\"LOGIN\",\"username\":\""
                            + c.username + "\",\"password\":\"LoadPass123!\"}");
                    assertTrue(login.path("ok").asBoolean(), "LOGIN failed for " + c.username + ": " + login);
                    c.token = login.path("token").asText();
                    return null;
                }));
            }
            for (Future<?> f : loginFutures) {
                f.get(30, TimeUnit.SECONDS);
            }
            setupPool.shutdown();
            assertEquals(CLIENT_COUNT, server.getSessionRegistry().size(), "All 100 clients should be online");

            // 2. Create 5 groups of 20 members each
            for (int g = 0; g < GROUP_COUNT; g++) {
                LoadClient leader = clients.get(g * (CLIENT_COUNT / GROUP_COUNT));
                JsonNode gc = leader.request("{\"id\":\"" + leader.nextId() + "\",\"type\":\"GROUP_CREATE\",\"name\":\"" + leader.groupName + "\"}");
                assertTrue(gc.path("ok").asBoolean(), "GROUP_CREATE failed: " + gc);
            }
            for (LoadClient c : clients) {
                if (c.index % (CLIENT_COUNT / GROUP_COUNT) != 0) {
                    JsonNode gj = c.request("{\"id\":\"" + c.nextId() + "\",\"type\":\"GROUP_JOIN\",\"name\":\"" + c.groupName + "\"}");
                    assertTrue(gj.path("ok").asBoolean(), "GROUP_JOIN failed for " + c.username + ": " + gj);
                }
            }

            // Sampler thread for peak threads & HikariCP active connections
            volatileStopSampler = false;
            Thread sampler = new Thread(() -> {
                while (!volatileStopSampler) {
                    peakThreads.accumulateAndGet(threadMx.getThreadCount(), Math::max);
                    peakPoolActive.accumulateAndGet(server.getDatabase().getPoolStats().activeConnections(), Math::max);
                    try {
                        Thread.sleep(25);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
            }, "load-sampler");
            sampler.setDaemon(true);
            sampler.start();

            // 3. Parallel messaging + retries + RESUME + mixed traffic
            Map<Long, String> ackedMsgIdToConv = new ConcurrentHashMap<>();
            Map<String, Long> clientMsgIdToAckedId = new ConcurrentHashMap<>();
            Set<Integer> resumeIndices = Set.of(0, 10, 20, 30, 40, 50, 60, 70, 80, 90);
            byte[] pngBytes = makeSmallPng();
            HttpClient httpsClient = HttpClient.newBuilder().sslContext(sslContext).build();

            long loadStartNanos = System.nanoTime();
            ExecutorService workerPool = Executors.newFixedThreadPool(CLIENT_COUNT);
            CountDownLatch startGate = new CountDownLatch(1);
            List<Future<?>> workerFutures = new ArrayList<>();

            for (LoadClient c : clients) {
                workerFutures.add(workerPool.submit(() -> {
                    startGate.await();
                    List<String> myClientMsgIds = new ArrayList<>();
                    List<Long> myAckedIds = new ArrayList<>();

                    for (int m = 0; m < MESSAGES_PER_CLIENT; m++) {
                        if (m == 10 && resumeIndices.contains(c.index)) {
                            c.reconnectAndResume(sendStartNanos, receiveLatenciesNanos);
                        }

                        boolean isGroup = (m % 2 == 1);
                        String conv = isGroup ? ("group:" + c.groupName) : ("user:" + c.pairUsername);
                        String cMsgId = UUID.randomUUID().toString();
                        long t0 = System.nanoTime();
                        String text = "msg-" + c.index + "-" + m + "|" + t0;
                        sendStartNanos.put(cMsgId, t0);
                        JsonNode reply = c.request("{\"id\":\"" + c.nextId() + "\",\"type\":\"SEND_MESSAGE\",\"conversation\":\""
                                + conv + "\",\"text\":\"" + text + "\",\"clientMsgId\":\"" + cMsgId + "\"}");
                        long t1 = System.nanoTime();
                        sendAckLatenciesNanos.add(t1 - t0);

                        assertTrue(reply.path("ok").asBoolean(), "SEND_MESSAGE failed for " + c.username + ": " + reply);
                        long msgId = reply.path("messageId").asLong();
                        assertTrue(msgId > 0);
                        ackedMsgIdToConv.put(msgId, conv);
                        clientMsgIdToAckedId.put(cMsgId, msgId);
                        myClientMsgIds.add(cMsgId);
                        myAckedIds.add(msgId);

                        // Retry 2 messages with SAME clientMsgId
                        if (m == 3 || m == 15) {
                            String retryConv = (m == 3) ? ("user:" + c.pairUsername) : ("group:" + c.groupName);
                            String retryCid = myClientMsgIds.get(m == 3 ? 0 : 1);
                            long expectedId = myAckedIds.get(m == 3 ? 0 : 1);
                            JsonNode retryReply = c.request("{\"id\":\"" + c.nextId() + "\",\"type\":\"SEND_MESSAGE\",\"conversation\":\""
                                    + retryConv + "\",\"text\":\"retry\",\"clientMsgId\":\"" + retryCid + "\"}");
                            assertTrue(retryReply.path("ok").asBoolean(), "Retry failed: " + retryReply);
                            assertEquals(expectedId, retryReply.path("messageId").asLong(), "Duplicate retry created new messageId!");
                        }

                        // Mixed traffic
                        if (c.index < 10 && m == 5) {
                            JsonNode tOn = c.request("{\"id\":\"" + c.nextId() + "\",\"type\":\"TYPING\",\"conversation\":\"user:"
                                    + c.pairUsername + "\",\"typing\":true}");
                            assertTrue(tOn.path("ok").asBoolean());
                        }
                        if (c.index >= 10 && c.index < 20 && m == 8) {
                            JsonNode rx = c.request("{\"id\":\"" + c.nextId() + "\",\"type\":\"REACT\",\"messageId\":"
                                    + msgId + ",\"emoji\":\"👍\",\"on\":true}");
                            assertTrue(rx.path("ok").asBoolean());
                        }
                        if (c.index >= 20 && c.index < 40 && m == 12 && !c.receivedMessageIds.isEmpty()) {
                            long recId = c.receivedMessageIds.iterator().next();
                            JsonNode md = c.request("{\"id\":\"" + c.nextId() + "\",\"type\":\"MARK_DELIVERED\",\"messageIds\":[" + recId + "]}");
                            assertTrue(md.path("ok").asBoolean());
                            JsonNode mr = c.request("{\"id\":\"" + c.nextId() + "\",\"type\":\"MARK_READ\",\"conversation\":\"group:"
                                    + c.groupName + "\",\"upToMessageId\":" + msgId + "}");
                            assertTrue(mr.path("ok").asBoolean());
                        }
                        if (c.index >= 40 && c.index < 45 && m == 14) {
                            // HTTPS attachment upload + send
                            HttpRequest upReq = HttpRequest.newBuilder(URI.create("https://127.0.0.1:" + httpPort + "/files/upload"))
                                    .header("Authorization", "Bearer " + c.token)
                                    .header("X-Filename", "load_" + c.index + ".png")
                                    .POST(HttpRequest.BodyPublishers.ofByteArray(pngBytes))
                                    .build();
                            HttpResponse<String> upResp = httpsClient.send(upReq, HttpResponse.BodyHandlers.ofString());
                            assertEquals(201, upResp.statusCode(), "Upload failed: " + upResp.body());
                            String attId = MAPPER.readTree(upResp.body()).path("attachment").path("id").asText();
                            String attCid = UUID.randomUUID().toString();
                            JsonNode attSend = c.request("{\"id\":\"" + c.nextId() + "\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:"
                                    + c.pairUsername + "\",\"text\":\"with-img\",\"attachmentId\":\"" + attId + "\",\"clientMsgId\":\"" + attCid + "\"}");
                            assertTrue(attSend.path("ok").asBoolean(), "Attachment SEND_MESSAGE failed: " + attSend);
                            ackedMsgIdToConv.put(attSend.path("messageId").asLong(), "user:" + c.pairUsername);
                        }
                    }
                    return null;
                }));
            }

            startGate.countDown();
            for (Future<?> f : workerFutures) {
                f.get(90, TimeUnit.SECONDS);
            }
            long loadElapsedNanos = System.nanoTime() - loadStartNanos;
            workerPool.shutdown();
            assertTrue(workerPool.awaitTermination(10, TimeUnit.SECONDS), "Worker pool did not terminate cleanly");

            // Allow in-flight recipient deliveries to settle briefly
            Thread.sleep(300);
            volatileStopSampler = true;
            sampler.join(1000);

            // 4. Verify zero deadlocks
            long[] deadlocked = threadMx.findDeadlockedThreads();
            assertNull(deadlocked, "Deadlock detected!");

            // 5. Verify DB invariants: zero duplicates, all acked messages present, receipt counts consistent
            try (Connection conn = server.getDatabase().getConnection();
                 Statement st = conn.createStatement()) {
                try (ResultSet rs = st.executeQuery(
                        "SELECT sender_id, client_msg_id, COUNT(*) AS cnt FROM messages WHERE client_msg_id IS NOT NULL GROUP BY sender_id, client_msg_id HAVING COUNT(*) > 1")) {
                    assertEquals(false, rs.next(), "Duplicate (sender_id, client_msg_id) found in database!");
                }
                int dbMsgCount;
                try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM messages")) {
                    rs.next();
                    dbMsgCount = rs.getInt(1);
                }
                assertEquals(ackedMsgIdToConv.size(), dbMsgCount, "DB message count must match unique acked messages");

                // Verify receipt counts in HISTORY match message_status table for group 1
                LoadClient g1Sender = clients.get(25);
                JsonNode g1Hist = g1Sender.request("{\"id\":\"" + g1Sender.nextId() + "\",\"type\":\"HISTORY\",\"conversation\":\"group:"
                        + g1Sender.groupName + "\",\"limit\":200}");
                assertTrue(g1Hist.path("ok").asBoolean());
                for (JsonNode m : g1Hist.path("messages")) {
                    if (g1Sender.username.equals(m.path("from").asText())) {
                        long mid = m.path("messageId").asLong();
                        int histDelivered = m.path("deliveredCount").asInt();
                        int histRead = m.path("readCount").asInt();
                        try (PreparedStatement ps = conn.prepareStatement(
                                "SELECT SUM(CASE WHEN status IN ('DELIVERED','READ') THEN 1 ELSE 0 END), "
                                        + "SUM(CASE WHEN status='READ' THEN 1 ELSE 0 END) "
                                        + "FROM message_status WHERE message_id = ?")) {
                            ps.setLong(1, mid);
                            try (ResultSet rs = ps.executeQuery()) {
                                rs.next();
                                assertEquals(rs.getInt(1), histDelivered, "deliveredCount mismatch for msg " + mid);
                                assertEquals(rs.getInt(2), histRead, "readCount mismatch for msg " + mid);
                            }
                        }
                    }
                }
            }

            // Verify live MESSAGE delivery for non-resumed DM pairs (e.g. pair 2,3 and 4,5)
            for (int p = 1; p <= 4; p++) {
                LoadClient a = clients.get(p * 2);
                LoadClient b = clients.get(p * 2 + 1);
                if (!resumeIndices.contains(a.index) && !resumeIndices.contains(b.index)) {
                    assertTrue(a.receivedMessageIds.size() >= 10, a.username + " should have received live DMs");
                    assertTrue(b.receivedMessageIds.size() >= 10, b.username + " should have received live DMs");
                }
            }

            // 6. Verify HISTORY ordering and completeness for all 5 groups and a sample of 10 DM pairs
            for (int g = 0; g < GROUP_COUNT; g++) {
                LoadClient member = clients.get(g * (CLIENT_COUNT / GROUP_COUNT) + 1);
                JsonNode hist = member.request("{\"id\":\"" + member.nextId() + "\",\"type\":\"HISTORY\",\"conversation\":\"group:"
                        + member.groupName + "\",\"limit\":200}");
                assertTrue(hist.path("ok").asBoolean());
                JsonNode msgs = hist.path("messages");
                assertEquals(200, msgs.size(), "Group " + member.groupName + " should have 200 messages");
                long prevId = 0;
                for (JsonNode m : msgs) {
                    long id = m.path("messageId").asLong();
                    assertTrue(id > prevId, "Group history not strictly ordered by id");
                    prevId = id;
                }
            }
            for (int p = 0; p < 10; p++) {
                LoadClient a = clients.get(p * 2);
                LoadClient b = clients.get(p * 2 + 1);
                JsonNode histA = a.request("{\"id\":\"" + a.nextId() + "\",\"type\":\"HISTORY\",\"conversation\":\"user:"
                        + b.username + "\",\"limit\":50}");
                JsonNode histB = b.request("{\"id\":\"" + b.username + "-" + b.nextId() + "\",\"type\":\"HISTORY\",\"conversation\":\"user:"
                        + a.username + "\",\"limit\":50}");
                assertTrue(histA.path("ok").asBoolean());
                assertTrue(histB.path("ok").asBoolean());
                assertEquals(histA.path("messages").size(), histB.path("messages").size());
                assertTrue(histA.path("messages").size() >= 20);
                long prevId = 0;
                for (JsonNode m : histA.path("messages")) {
                    long id = m.path("messageId").asLong();
                    assertTrue(id > prevId, "DM history not strictly ordered by id");
                    prevId = id;
                }
            }

            // Verify no SEVERE server logs
            assertTrue(severeLogs.isEmpty(), "Server logged SEVERE errors: " + severeLogs);

            // 7. Disconnect all 100 clients and assert zero leaked sessions, DB connections, or handler threads
            for (LoadClient c : clients) {
                c.close();
            }
            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline) {
                if (server.getSessionRegistry().size() == 0
                        && server.getDatabase().getPoolStats().activeConnections() == 0) {
                    break;
                }
                Thread.sleep(50);
            }
            assertEquals(0, server.getSessionRegistry().size(), "SessionRegistry leaked sessions");
            Database.PoolStats finalPool = server.getDatabase().getPoolStats();
            assertEquals(0, finalPool.activeConnections(), "HikariCP leaked active connections: " + finalPool);

            // Check no leaked chat writer / handler threads
            ThreadInfo[] infos = threadMx.dumpAllThreads(false, false);
            long leakedWriters = Arrays.stream(infos)
                    .filter(ti -> ti.getThreadName().startsWith("chat-writer-"))
                    .count();
            assertEquals(0, leakedWriters, "Leaked chat-writer threads after disconnect");

            System.gc();
            long heapAfterBytes = usedHeapBytes();

            // 8. Report metrics
            double elapsedSec = loadElapsedNanos / 1_000_000_000.0;
            double msgsPerSec = ackedMsgIdToConv.size() / elapsedSec;
            double ackP50 = percentileMs(sendAckLatenciesNanos, 50);
            double ackP95 = percentileMs(sendAckLatenciesNanos, 95);
            double ackP99 = percentileMs(sendAckLatenciesNanos, 99);
            double recP50 = percentileMs(receiveLatenciesNanos, 50);
            double recP95 = percentileMs(receiveLatenciesNanos, 95);
            double recP99 = percentileMs(receiveLatenciesNanos, 99);

            System.out.println("=== LOAD TEST SUMMARY ===");
            System.out.printf("Transport: TLS (TLSv1.3/TLSv1.2), DB: %s (pool max=%d)%n",
                    usingMysql ? "MySQL 8" : "SQLite", cfg.getDbPoolMaxSize());
            System.out.printf("Clients: %d, Total acked messages: %d, Elapsed: %.2fs, Throughput: %.1f msg/s%n",
                    CLIENT_COUNT, ackedMsgIdToConv.size(), elapsedSec, msgsPerSec);
            System.out.printf("Send-Ack latency (ms): p50=%.2f, p95=%.2f, p99=%.2f%n", ackP50, ackP95, ackP99);
            System.out.printf("Recipient-Receive latency (ms, n=%d): p50=%.2f, p95=%.2f, p99=%.2f%n",
                    receiveLatenciesNanos.size(), recP50, recP95, recP99);
            System.out.printf("Threads: baseline=%d, peak=%d, final=%d%n",
                    baselineThreads, peakThreads.get(), threadMx.getThreadCount());
            System.out.printf("Heap used: before=%.1f MB, after=%.1f MB%n",
                    heapBeforeBytes / (1024.0 * 1024.0), heapAfterBytes / (1024.0 * 1024.0));
            System.out.printf("HikariCP: peakActive=%d, finalActive=%d, finalIdle=%d, finalTotal=%d%n",
                    peakPoolActive.get(), finalPool.activeConnections(), finalPool.idleConnections(), finalPool.totalConnections());
            System.out.println("=========================");
        } finally {
            rootLogger.removeHandler(errorCapture);
            for (LoadClient c : clients) {
                c.close();
            }
            if (mysqlTestDb != null && mysqlAdminUrl != null) {
                try {
                    Config base = Config.load();
                    try (Connection c = DriverManager.getConnection(mysqlAdminUrl, base.getDbUser(), base.getDbPassword());
                         Statement st = c.createStatement()) {
                        st.execute("DROP DATABASE IF EXISTS " + mysqlTestDb);
                    }
                } catch (SQLException ignored) {
                }
            }
        }
    }

    private volatile boolean volatileStopSampler;

    private static long usedHeapBytes() {
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }

    private static double percentileMs(List<Long> nanosList, int percentile) {
        if (nanosList.isEmpty()) {
            return 0.0;
        }
        long[] copy;
        synchronized (nanosList) {
            copy = new long[nanosList.size()];
            for (int i = 0; i < copy.length; i++) {
                copy[i] = nanosList.get(i);
            }
        }
        Arrays.sort(copy);
        int idx = (int) Math.ceil((percentile / 100.0) * copy.length) - 1;
        idx = Math.max(0, Math.min(idx, copy.length - 1));
        return copy[idx] / 1_000_000.0;
    }

    private static byte[] makeSmallPng() throws IOException {
        BufferedImage img = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }

    private static SSLContext trustContextForCert(Path certPath) throws Exception {
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        try (InputStream in = Files.newInputStream(certPath)) {
            Certificate cert = CertificateFactory.getInstance("X.509").generateCertificate(in);
            ks.setCertificateEntry("test-cert", cert);
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ks);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, tmf.getTrustManagers(), null);
        return ctx;
    }

    private static void generateCert(Path ksPath, Path crtPath) throws Exception {
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        runProcess(List.of(
                keytool, "-genkeypair",
                "-alias", "chatserver",
                "-keyalg", "RSA",
                "-keysize", "2048",
                "-storetype", "PKCS12",
                "-keystore", ksPath.toString(),
                "-storepass", KEYSTORE_PASS,
                "-validity", "1",
                "-dname", "CN=localhost",
                "-ext", "SAN=dns:localhost,ip:127.0.0.1"
        ));
        runProcess(List.of(
                keytool, "-exportcert",
                "-alias", "chatserver",
                "-keystore", ksPath.toString(),
                "-storepass", KEYSTORE_PASS,
                "-rfc",
                "-file", crtPath.toString()
        ));
    }

    private static void runProcess(List<String> cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = p.waitFor();
        if (exit != 0) {
            throw new IllegalStateException("Command failed (" + exit + "): " + output);
        }
    }
}
