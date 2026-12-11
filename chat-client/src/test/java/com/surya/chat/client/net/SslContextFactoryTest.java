package com.surya.chat.client.net;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.client.service.AuthService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SslContextFactoryTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PASS = "changeit";

    @TempDir
    Path tempDir;

    @Test
    void testConnectionSucceedsWithTrustedCertAndRejectsWrongCertAndWrongHost() throws Exception {
        Path ks = tempDir.resolve("srv.p12");
        Path crt = tempDir.resolve("srv.crt");
        generateCert(ks, crt, "dns:localhost,ip:127.0.0.1");

        Path otherKs = tempDir.resolve("other.p12");
        Path otherCrt = tempDir.resolve("other.crt");
        generateCert(otherKs, otherCrt, "dns:localhost,ip:127.0.0.1");

        Path wrongHostKs = tempDir.resolve("wronghost.p12");
        Path wrongHostCrt = tempDir.resolve("wronghost.crt");
        generateCert(wrongHostKs, wrongHostCrt, "dns:wrong.example.com");

        try (SSLServerSocket server = createTlsServer(ks)) {
            Thread t = new Thread(() -> {
                while (!server.isClosed()) {
                    try (SSLSocket s = (SSLSocket) server.accept();
                         BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                         PrintWriter out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true)) {
                        JsonNode hello = MAPPER.readTree(in.readLine());
                        out.println("{\"id\":\"" + hello.path("id").asText() + "\",\"ok\":true,\"protocol\":2}");
                        JsonNode ping = MAPPER.readTree(in.readLine());
                        out.println("{\"id\":\"" + ping.path("id").asText() + "\",\"ok\":true}");
                    } catch (Exception ignored) {
                    }
                }
            });
            t.setDaemon(true);
            t.start();

            AuthService auth = new AuthService();

            // Trusted cert -> succeeds and reports TLS protocol
            AuthService.TestResult ok = auth.testConnection("127.0.0.1", server.getLocalPort(), true, crt.toString());
            assertTrue(ok.success(), "Expected success but got: " + ok.message());
            assertTrue(ok.message().contains("TLSv1."), "Got: " + ok.message());

            // Wrong trusted cert -> clear untrusted error
            AuthService.TestResult untrusted = auth.testConnection("127.0.0.1", server.getLocalPort(), true, otherCrt.toString());
            assertFalse(untrusted.success());
            assertTrue(untrusted.message().contains("Certificate not trusted"), "Got: " + untrusted.message());
        }

        // Wrong hostname in cert -> clear hostname mismatch error
        try (SSLServerSocket hostServer = createTlsServer(wrongHostKs)) {
            Thread t2 = new Thread(() -> {
                try (SSLSocket s = (SSLSocket) hostServer.accept()) {
                    s.startHandshake();
                } catch (Exception ignored) {
                }
            });
            t2.setDaemon(true);
            t2.start();

            AuthService auth = new AuthService();
            AuthService.TestResult badHost = auth.testConnection("127.0.0.1", hostServer.getLocalPort(), true, wrongHostCrt.toString());
            assertFalse(badHost.success());
            assertTrue(badHost.message().contains("Certificate does not match the host"), "Got: " + badHost.message());
        }
    }

    private static SSLServerSocket createTlsServer(Path ksPath) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(ksPath)) {
            ks.load(in, PASS.toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, PASS.toCharArray());
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        SSLServerSocket ss = (SSLServerSocket) ctx.getServerSocketFactory().createServerSocket(0);
        ss.setEnabledProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
        return ss;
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
}
