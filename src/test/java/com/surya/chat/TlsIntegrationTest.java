package com.surya.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.util.Config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TlsIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PASS = "changeit";

    @TempDir
    Path tempDir;

    @Test
    void tlsClientConnectsLogsInExchangesMessagesAndRejectsInvalidPeers() throws Exception {
        Path serverKs = tempDir.resolve("server.p12");
        Path serverCrt = tempDir.resolve("server.crt");
        generateCert(serverKs, serverCrt, "dns:localhost,ip:127.0.0.1");

        Path otherKs = tempDir.resolve("other.p12");
        Path otherCrt = tempDir.resolve("other.crt");
        generateCert(otherKs, otherCrt, "dns:localhost,ip:127.0.0.1");

        Config cfg = Config.builder(0, "jdbc:sqlite:" + tempDir.resolve("tls.db"), "", "", 1)
                .tls(true, true, 0, serverKs.toString(), PASS, "TLSv1.3", "TLSv1.2")
                .build();

        try (ChatServer server = new ChatServer(cfg)) {
            server.bind();
            new Thread(server::acceptLoop, "tls-accept").start();
            int tlsPort = server.getTlsPort();

            SSLContext validCtx = trustContextForCert(serverCrt);
            SSLContext wrongCtx = trustContextForCert(otherCrt);

            // 1. Valid TLS client connects, registers/logs in, and exchanges messages
            try (SSLSocket s1 = connectTls(validCtx, "127.0.0.1", tlsPort, true);
                 BufferedReader in1 = reader(s1);
                 PrintWriter out1 = writer(s1)) {
                out1.println("{\"id\":\"h1\",\"type\":\"HELLO\",\"protocol\":2,\"client\":\"test\"}");
                assertTrue(MAPPER.readTree(in1.readLine()).path("ok").asBoolean());

                out1.println("{\"id\":\"r1\",\"type\":\"REGISTER\",\"username\":\"alice\",\"password\":\"pass1234\"}");
                assertTrue(MAPPER.readTree(in1.readLine()).path("ok").asBoolean());
                out1.println("{\"id\":\"l1\",\"type\":\"LOGIN\",\"username\":\"alice\",\"password\":\"pass1234\"}");
                assertTrue(MAPPER.readTree(in1.readLine()).path("ok").asBoolean());

                try (SSLSocket s2 = connectTls(validCtx, "127.0.0.1", tlsPort, true);
                     BufferedReader in2 = reader(s2);
                     PrintWriter out2 = writer(s2)) {
                    out2.println("{\"id\":\"h2\",\"type\":\"HELLO\",\"protocol\":2,\"client\":\"test\"}");
                    assertTrue(MAPPER.readTree(in2.readLine()).path("ok").asBoolean());
                    out2.println("{\"id\":\"r2\",\"type\":\"REGISTER\",\"username\":\"bob\",\"password\":\"pass1234\"}");
                    assertTrue(MAPPER.readTree(in2.readLine()).path("ok").asBoolean());
                    out2.println("{\"id\":\"l2\",\"type\":\"LOGIN\",\"username\":\"bob\",\"password\":\"pass1234\"}");
                    assertTrue(MAPPER.readTree(in2.readLine()).path("ok").asBoolean());

                    out1.println("{\"id\":\"m1\",\"type\":\"SEND_MESSAGE\",\"conversation\":\"user:bob\",\"text\":\"secret hi\",\"clientMsgId\":\"" + UUID.randomUUID() + "\"}");
                    JsonNode sendReply = MAPPER.readTree(in1.readLine());
                    while (sendReply.has("event")) {
                        sendReply = MAPPER.readTree(in1.readLine());
                    }
                    assertTrue(sendReply.path("ok").asBoolean());

                    // Bob sees STATUS + MESSAGE
                    JsonNode first = MAPPER.readTree(in2.readLine());
                    if ("STATUS".equals(first.path("event").asText())) {
                        first = MAPPER.readTree(in2.readLine());
                    }
                    assertEquals("MESSAGE", first.path("event").asText());
                    assertEquals("secret hi", first.path("text").asText());
                }
            }

            // 2. Plain client is refused when tls.required=true (only TLS listener runs)
            try (Socket plain = new Socket("127.0.0.1", tlsPort);
                 BufferedReader inPlain = reader(plain);
                 PrintWriter outPlain = writer(plain)) {
                outPlain.println("{\"id\":\"h\",\"type\":\"HELLO\",\"protocol\":2,\"client\":\"plain\"}");
                // TLS server sends a binary TLS alert or closes without any JSON reply
                String line = inPlain.readLine();
                assertTrue(line == null || !line.trim().startsWith("{"));
            } catch (IOException expected) {
                // Connection reset / aborted by TLS server is also expected
            }

            // 3. Client with wrong trusted certificate is rejected
            assertThrows(SSLException.class, () -> {
                try (SSLSocket badCert = connectTls(wrongCtx, "127.0.0.1", tlsPort, true)) {
                    // handshake already triggered in connectTls
                }
            });

            // 4. TLS 1.0 or 1.1 client is refused
            assertThrows(SSLException.class, () -> {
                try (SSLSocket legacy = (SSLSocket) validCtx.getSocketFactory().createSocket("127.0.0.1", tlsPort)) {
                    legacy.setEnabledProtocols(new String[]{"TLSv1.1"});
                    legacy.startHandshake();
                }
            });

            // 5. Silent connection is closed by handshake timeout
            try (Socket silent = new Socket("127.0.0.1", tlsPort);
                 BufferedReader inSilent = reader(silent)) {
                String line = inSilent.readLine();
                assertTrue(line == null || !line.trim().startsWith("{"));
            } catch (IOException expected) {
                // Closed by server timeout
            }
        }
    }

    @Test
    void rejectsCertificateWithWrongHostname() throws Exception {
        Path wrongHostKs = tempDir.resolve("wronghost.p12");
        Path wrongHostCrt = tempDir.resolve("wronghost.crt");
        generateCert(wrongHostKs, wrongHostCrt, "dns:other.example.com");

        Config cfg = Config.builder(0, "jdbc:sqlite:" + tempDir.resolve("tls-host.db"), "", "", 1)
                .tls(true, true, 0, wrongHostKs.toString(), PASS, "TLSv1.3", "TLSv1.2")
                .build();

        try (ChatServer server = new ChatServer(cfg)) {
            server.bind();
            new Thread(server::acceptLoop, "tls-host-accept").start();
            SSLContext ctx = trustContextForCert(wrongHostCrt);

            assertThrows(SSLException.class, () -> {
                try (SSLSocket s = connectTls(ctx, "127.0.0.1", server.getTlsPort(), true)) {
                    // HTTPS endpoint identification fails against 127.0.0.1
                }
            });
        }
    }

    private static SSLSocket connectTls(SSLContext ctx, String host, int port, boolean verifyHost) throws IOException {
        SSLSocket socket = (SSLSocket) ctx.getSocketFactory().createSocket(host, port);
        if (verifyHost) {
            SSLParameters params = socket.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(params);
        }
        socket.startHandshake();
        return socket;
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

    private static void generateCert(Path ksPath, Path crtPath, String san) throws Exception {
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        runProcess(List.of(
                keytool, "-genkeypair",
                "-alias", "chatserver",
                "-keyalg", "RSA",
                "-keysize", "2048",
                "-storetype", "PKCS12",
                "-keystore", ksPath.toString(),
                "-storepass", PASS,
                "-validity", "1",
                "-dname", "CN=test, O=Chat",
                "-ext", "SAN=" + san
        ));
        runProcess(List.of(
                keytool, "-exportcert",
                "-alias", "chatserver",
                "-keystore", ksPath.toString(),
                "-storepass", PASS,
                "-rfc",
                "-file", crtPath.toString()
        ));
    }

    private static void runProcess(List<String> cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int code = p.waitFor();
        if (code != 0) {
            throw new IllegalStateException("keytool failed (" + code + "): " + out);
        }
    }

    private static BufferedReader reader(Socket socket) throws IOException {
        return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    }

    private static PrintWriter writer(Socket socket) throws IOException {
        return new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
    }
}
