package com.surya.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.service.FileValidationService;
import com.surya.chat.util.Config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Phase23AttachmentsIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-08T12:00:00Z");

        @Override
        public java.time.ZoneId getZone() { return ZoneOffset.UTC; }

        @Override
        public Clock withZone(java.time.ZoneId zone) { return this; }

        @Override
        public Instant instant() { return now; }

        void advanceSeconds(long seconds) { now = now.plusSeconds(seconds); }
    }

    @Test
    void uploadValidationSecurityAuthLifecycleThumbnailsAndNonBlockingChat(@TempDir Path tempDir) throws Exception {
        Path dbFile = tempDir.resolve("p23.db");
        Path storageDir = tempDir.resolve("att_store");
        MutableClock clock = new MutableClock();

        Config config = Config.builder(0, "jdbc:sqlite:" + dbFile.toAbsolutePath(), "", "", 2)
                .fileHttpPort(0)
                .fileStorageDir(storageDir.toString())
                .fileMaxBytes(256 * 1024L) // 256 KB for fast streaming size-limit test
                .fileOrphanTtlMinutes(60)
                .fileUploadRatePerMinute(20)
                .fileMaxConcurrentUploadsPerUser(2)
                .build();

        try (ChatServer server = new ChatServer(config, clock)) {
            server.bind();
            Thread acceptThread = new Thread(server::acceptLoop, "p23-accept");
            acceptThread.setDaemon(true);
            acceptThread.start();

            int chatPort = server.getPort();
            int httpPort = server.getFileHttpPort();
            HttpClient http = HttpClient.newHttpClient();
            String baseHttp = "http://127.0.0.1:" + httpPort;

            try (Socket sAlice = new Socket("127.0.0.1", chatPort);
                 Socket sBob = new Socket("127.0.0.1", chatPort);
                 Socket sCharlie = new Socket("127.0.0.1", chatPort)) {

                BufferedReader inA = reader(sAlice); PrintWriter outA = writer(sAlice);
                BufferedReader inB = reader(sBob); PrintWriter outB = writer(sBob);
                BufferedReader inC = reader(sCharlie); PrintWriter outC = writer(sCharlie);

                String tokA = registerAndLogin(outA, inA, "alice");
                String tokB = registerAndLogin(outB, inB, "bob");
                String tokC = registerAndLogin(outC, inC, "charlie");

                // 1. 401 without token or invalid token
                HttpResponse<String> unauth = http.send(
                        HttpRequest.newBuilder(URI.create(baseHttp + "/files/upload"))
                                .POST(HttpRequest.BodyPublishers.ofByteArray("hi".getBytes(StandardCharsets.UTF_8)))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(401, unauth.statusCode());

                // 2. Content sniffing rejections
                byte[] exeBytes = new byte[]{'M', 'Z', 0x00, 0x01, 0x02};
                assertEquals(415, upload(http, baseHttp, tokA, "photo.png", exeBytes).statusCode());

                byte[] pdfBytes = "%PDF-1.4\n1 0 obj\n<<>>\nendobj\n".getBytes(StandardCharsets.UTF_8);
                assertEquals(415, upload(http, baseHttp, tokA, "fake.png", pdfBytes).statusCode());

                assertEquals(400, upload(http, baseHttp, tokA, "empty.txt", new byte[0]).statusCode());

                byte[] corruptPng = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x01};
                assertEquals(400, upload(http, baseHttp, tokA, "bad.png", corruptPng).statusCode());

                byte[] txtWithNul = new byte[]{'h', 'e', 'l', 0, 'o'};
                assertEquals(415, upload(http, baseHttp, tokA, "bad.txt", txtWithNul).statusCode());

                // Zip bomb DOCX (> 50 MB uncompressed)
                byte[] zipBombDocx = makeZipBombDocx();
                if (zipBombDocx.length <= 256 * 1024L) {
                    assertEquals(400, upload(http, baseHttp, tokA, "bomb.docx", zipBombDocx).statusCode());
                }

                // 3. Streaming size limit enforcement (no Content-Length / chunked) + partial file removed
                int filesBefore = (int) Files.list(storageDir).count();
                byte[] oversized = new byte[300 * 1024];
                Arrays.fill(oversized, (byte) 'A');
                HttpResponse<String> tooBig = uploadChunked(baseHttp, tokA, "big.txt", oversized);
                assertEquals(413, tooBig.statusCode());
                assertTrue(tooBig.body().contains("FILE_TOO_LARGE"));
                assertEquals(filesBefore, Files.list(storageDir).count(), "Partial oversized file must be deleted");

                // 4. Sanitization + valid uploads (PNG, JPG, PDF, DOCX, TXT)
                byte[] pngBytes = makeTestImage("png", 640, 480);
                HttpResponse<String> pngResp = upload(http, baseHttp, tokA, "../../evil\\path\\photo\u0007.png", pngBytes);
                assertEquals(201, pngResp.statusCode());
                JsonNode pngAtt = MAPPER.readTree(pngResp.body()).get("attachment");
                assertEquals("photo.png", pngAtt.get("name").asText());
                assertEquals("image/png", pngAtt.get("mime").asText());
                assertTrue(pngAtt.get("hasThumb").asBoolean());
                String pngId = pngAtt.get("id").asText();

                byte[] jpgBytes = makeTestImage("jpg", 500, 300);
                HttpResponse<String> jpgResp = upload(http, baseHttp, tokA, "pic.jpg", jpgBytes);
                assertEquals(201, jpgResp.statusCode());
                String jpgId = MAPPER.readTree(jpgResp.body()).get("attachment").get("id").asText();

                HttpResponse<String> pdfResp = upload(http, baseHttp, tokA, "doc.pdf", pdfBytes);
                assertEquals(201, pdfResp.statusCode());
                String pdfId = MAPPER.readTree(pdfResp.body()).get("attachment").get("id").asText();

                byte[] docxBytes = makeValidDocx();
                HttpResponse<String> docxResp = upload(http, baseHttp, tokA, "report.docx", docxBytes);
                assertEquals(201, docxResp.statusCode());

                byte[] txtBytes = "Hello UTF-8 text!".getBytes(StandardCharsets.UTF_8);
                HttpResponse<String> txtResp = upload(http, baseHttp, tokA, "note.txt", txtBytes);
                assertEquals(201, txtResp.statusCode());
                String txtId = MAPPER.readTree(txtResp.body()).get("attachment").get("id").asText();

                // Verify stored filenames are random hex and do not leak original names
                assertTrue(Files.list(storageDir).noneMatch(p -> p.getFileName().toString().contains("photo")));

                // 5. Thumbnail check + non-image thumb 404
                HttpResponse<byte[]> thumbOk = download(http, baseHttp, tokA, "/files/" + pngId + "/thumb");
                assertEquals(200, thumbOk.statusCode());
                assertEquals("nosniff", thumbOk.headers().firstValue("X-Content-Type-Options").orElse(""));
                assertTrue(thumbOk.headers().firstValue("Content-Disposition").orElse("").startsWith("inline;"));
                BufferedImage thumbImg = ImageIO.read(new java.io.ByteArrayInputStream(thumbOk.body()));
                assertTrue(thumbImg.getWidth() <= 320 && thumbImg.getHeight() <= 320);

                assertEquals(404, download(http, baseHttp, tokA, "/files/" + txtId + "/thumb").statusCode());

                // 6. Path traversal rejection
                assertEquals(400, download(http, baseHttp, tokA, "/files/..%2F..%2Fsecret").statusCode());

                // 7. Attach only own & only once
                outB.println("{\"id\":\"steal\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:alice\",\"text\":\"\",\"attachmentId\":\"" + txtId + "\"}");
                assertEquals("FORBIDDEN", readReply(inB, "steal").path("error").asText());

                // Alice sends pngId to Bob (DM)
                outA.println("{\"id\":\"dm1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"see pic\",\"attachmentId\":\"" + pngId + "\"}");
                JsonNode dm1Reply = readReply(inA, "dm1");
                assertTrue(dm1Reply.path("ok").asBoolean());
                long dm1MsgId = dm1Reply.path("messageId").asLong();

                // Re-attaching pngId fails
                outA.println("{\"id\":\"dmDup\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"\",\"attachmentId\":\"" + pngId + "\"}");
                assertEquals("FORBIDDEN", readReply(inA, "dmDup").path("error").asText());

                // Bob can download pngId, Charlie gets 403 FORBIDDEN
                assertEquals(200, download(http, baseHttp, tokB, "/files/" + pngId).statusCode());
                assertEquals(403, download(http, baseHttp, tokC, "/files/" + pngId).statusCode());

                // 8. Group attachment + removed member loses access
                outA.println("{\"id\":\"gc\",\"type\":\"GROUP_CREATE\",\"name\":\"filesgrp\"}");
                assertTrue(readReply(inA, "gc").path("ok").asBoolean());
                outA.println("{\"id\":\"ga\",\"type\":\"GROUP_ADD_MEMBER\",\"group\":\"filesgrp\",\"user\":\"bob\"}");
                assertTrue(readReply(inA, "ga").path("ok").asBoolean());

                outA.println("{\"id\":\"gm\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"group:filesgrp\",\"text\":\"\",\"attachmentId\":\"" + pdfId + "\"}");
                assertTrue(readReply(inA, "gm").path("ok").asBoolean());
                assertEquals(200, download(http, baseHttp, tokB, "/files/" + pdfId).statusCode());
                assertEquals(403, download(http, baseHttp, tokC, "/files/" + pdfId).statusCode());

                outA.println("{\"id\":\"gr\",\"type\":\"GROUP_REMOVE_MEMBER\",\"group\":\"filesgrp\",\"user\":\"bob\"}");
                assertTrue(readReply(inA, "gr").path("ok").asBoolean());
                assertEquals(403, download(http, baseHttp, tokB, "/files/" + pdfId).statusCode());

                // 9. Soft delete removes files + returns 410 GONE
                outA.println("{\"id\":\"del1\",\"type\":\"DELETE_MESSAGE\",\"messageId\":" + dm1MsgId + "}");
                assertTrue(readReply(inA, "del1").path("ok").asBoolean());
                assertEquals(410, download(http, baseHttp, tokA, "/files/" + pngId).statusCode());
                assertEquals(410, download(http, baseHttp, tokB, "/files/" + pngId + "/thumb").statusCode());

                // 10. Non-blocking chat while slow upload is in progress
                long tIdle0 = System.currentTimeMillis();
                outB.println("{\"id\":\"fast_idle\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:charlie\",\"text\":\"idle msg\"}");
                assertTrue(readReply(inB, "fast_idle").path("ok").asBoolean());
                long idleMs = Math.max(1L, System.currentTimeMillis() - tIdle0);

                CountDownLatch slowStarted = new CountDownLatch(1);
                CountDownLatch releaseSlow = new CountDownLatch(1);
                AtomicReference<Integer> slowStatus = new AtomicReference<>();
                Thread slowUpload = new Thread(() -> {
                    try {
                        URL url = URI.create(baseHttp + "/files/upload").toURL();
                        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                        conn.setRequestMethod("POST");
                        conn.setDoOutput(true);
                        conn.setChunkedStreamingMode(1024);
                        conn.setRequestProperty("Authorization", "Bearer " + tokA);
                        conn.setRequestProperty("X-Filename", "slow.txt");
                        try (OutputStream os = conn.getOutputStream()) {
                            os.write("slow-start-".getBytes(StandardCharsets.UTF_8));
                            os.flush();
                            slowStarted.countDown();
                            releaseSlow.await(10, TimeUnit.SECONDS);
                            os.write("slow-end".getBytes(StandardCharsets.UTF_8));
                        }
                        slowStatus.set(conn.getResponseCode());
                    } catch (Exception e) {
                        slowStatus.set(-1);
                    }
                });
                slowUpload.start();
                assertTrue(slowStarted.await(10, TimeUnit.SECONDS));

                long t0 = System.currentTimeMillis();
                outB.println("{\"id\":\"fast\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:charlie\",\"text\":\"fast msg\"}");
                assertTrue(readReply(inB, "fast").path("ok").asBoolean());
                long elapsed = System.currentTimeMillis() - t0;
                assertTrue(slowUpload.isAlive(), "Slow upload should still be blocked while chat completes");
                long maxAllowedMs = Math.max(2000L, idleMs * 10L);
                assertTrue(elapsed < maxAllowedMs,
                        "Chat message delayed during upload: " + elapsed + "ms (idle=" + idleMs + "ms, limit=" + maxAllowedMs + "ms)");

                releaseSlow.countDown();
                slowUpload.join(10000);
                assertEquals(201, slowStatus.get());

                // 11. Orphan cleanup after TTL
                clock.advanceSeconds(70 * 60L);
                int cleaned = server.getAttachmentService().cleanupOrphans();
                assertTrue(cleaned >= 2, "Expected unattached jpg/docx/txt orphans cleaned up");
                assertEquals(404, download(http, baseHttp, tokA, "/files/" + jpgId).statusCode());
            }
        }
    }

    @Test
    void uploadRateLimitEnforced(@TempDir Path tempDir) throws Exception {
        Path dbFile = tempDir.resolve("p23rl.db");
        Path storageDir = tempDir.resolve("att_rl");
        Config config = Config.builder(0, "jdbc:sqlite:" + dbFile.toAbsolutePath(), "", "", 2)
                .fileHttpPort(0)
                .fileStorageDir(storageDir.toString())
                .fileUploadRatePerMinute(2)
                .build();

        try (ChatServer server = new ChatServer(config)) {
            server.bind();
            Thread acceptThread = new Thread(server::acceptLoop, "p23rl-accept");
            acceptThread.setDaemon(true);
            acceptThread.start();

            HttpClient http = HttpClient.newHttpClient();
            String baseHttp = "http://127.0.0.1:" + server.getFileHttpPort();
            try (Socket s = new Socket("127.0.0.1", server.getPort())) {
                BufferedReader in = reader(s);
                PrintWriter out = writer(s);
                String tok = registerAndLogin(out, in, "alice");
                byte[] txt = "hi".getBytes(StandardCharsets.UTF_8);
                assertEquals(201, upload(http, baseHttp, tok, "a.txt", txt).statusCode());
                assertEquals(201, upload(http, baseHttp, tok, "b.txt", txt).statusCode());
                assertEquals(429, upload(http, baseHttp, tok, "c.txt", txt).statusCode());
            }
        }
    }

    private static HttpResponse<String> upload(HttpClient http, String base, String token, String name, byte[] body)
            throws Exception {
        String encoded = java.net.URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
        return http.send(
                HttpRequest.newBuilder(URI.create(base + "/files/upload"))
                        .header("Authorization", "Bearer " + token)
                        .header("X-Filename", encoded)
                        .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpResponse<String> uploadChunked(String base, String token, String name, byte[] body)
            throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        return http.send(
                HttpRequest.newBuilder(URI.create(base + "/files/upload"))
                        .header("Authorization", "Bearer " + token)
                        .header("X-Filename", name)
                        .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new java.io.ByteArrayInputStream(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpResponse<byte[]> download(HttpClient http, String base, String token, String path)
            throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(base + path))
                        .header("Authorization", "Bearer " + token)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private static byte[] makeTestImage(String format, int w, int h) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, format, baos);
        return baos.toByteArray();
    }

    private static byte[] makeValidDocx() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            zos.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zos.write("<Types/>".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("word/document.xml"));
            zos.write("<w:document/>".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return baos.toByteArray();
    }

    private static byte[] makeZipBombDocx() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            zos.setLevel(9);
            zos.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zos.write("<Types/>".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("word/huge.xml"));
            byte[] zeros = new byte[1024 * 1024];
            for (int i = 0; i < 52; i++) {
                zos.write(zeros);
            }
            zos.closeEntry();
        }
        return baos.toByteArray();
    }

    private static String registerAndLogin(PrintWriter out, BufferedReader in, String user) throws IOException {
        out.println("{\"id\":\"h_" + user + "\",\"type\":\"HELLO\",\"protocol\":2,\"client\":\"test\"}");
        assertTrue(readReply(in, "h_" + user).path("ok").asBoolean());
        out.println("{\"id\":\"r_" + user + "\",\"type\":\"REGISTER\",\"username\":\"" + user + "\",\"password\":\"pass1234\"}");
        assertTrue(readReply(in, "r_" + user).path("ok").asBoolean());
        out.println("{\"id\":\"l_" + user + "\",\"type\":\"LOGIN\",\"username\":\"" + user + "\",\"password\":\"pass1234\"}");
        JsonNode login = readReply(in, "l_" + user);
        assertTrue(login.path("ok").asBoolean());
        return login.path("token").asText();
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

    private static BufferedReader reader(Socket s) throws IOException {
        return new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
    }

    private static PrintWriter writer(Socket s) throws IOException {
        return new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);
    }
}
