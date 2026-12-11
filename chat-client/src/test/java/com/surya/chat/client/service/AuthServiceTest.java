package com.surya.chat.client.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.client.service.AuthService.AuthResult;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void registerThenLoginSucceeds() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true)) {
                    JsonNode hello = MAPPER.readTree(in.readLine());
                    assertEquals("HELLO", hello.path("type").asText());
                    assertEquals(2, hello.path("protocol").asInt());
                    out.println("{\"id\":\"" + hello.path("id").asText() + "\",\"ok\":true,\"protocol\":2}");

                    JsonNode reg = MAPPER.readTree(in.readLine());
                    assertEquals("REGISTER", reg.path("type").asText());
                    assertEquals("surya", reg.path("username").asText());
                    assertEquals("pass1234", reg.path("password").asText());
                    out.println("{\"id\":\"" + reg.path("id").asText() + "\",\"ok\":true,\"username\":\"surya\"}");

                    JsonNode login = MAPPER.readTree(in.readLine());
                    assertEquals("LOGIN", login.path("type").asText());
                    assertEquals("surya", login.path("username").asText());
                    assertEquals("pass1234", login.path("password").asText());
                    out.println("{\"id\":\"" + login.path("id").asText() + "\",\"ok\":true,\"username\":\"surya\"}");
                } catch (Exception ignored) {
                }
            });
            t.start();

            AuthService auth = new AuthService();
            AuthResult result = auth.authenticate("127.0.0.1", server.getLocalPort(), "surya", "pass1234", true, null, null);
            assertTrue(result.success());
            assertEquals("surya", result.username());
            assertNotNull(result.connection());
            result.connection().close();
        }
    }

    @Test
    void returnsServerErrorReasonOnFailure() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true)) {
                    JsonNode hello = MAPPER.readTree(in.readLine());
                    out.println("{\"id\":\"" + hello.path("id").asText() + "\",\"ok\":true,\"protocol\":2}");

                    JsonNode login = MAPPER.readTree(in.readLine());
                    out.println("{\"id\":\"" + login.path("id").asText() + "\",\"ok\":false,\"error\":\"INVALID_CREDENTIALS\",\"message\":\"Invalid username or password\"}");
                } catch (Exception ignored) {
                }
            });
            t.start();

            AuthService auth = new AuthService();
            AuthResult result = auth.authenticate("127.0.0.1", server.getLocalPort(), "surya", "wrong", false, null, null);
            assertFalse(result.success());
            assertEquals("Invalid username or password", result.errorMessage());
        }
    }

    @Test
    void returnsFriendlyErrorWhenServerIsOff() throws Exception {
        int unusedPort;
        try (ServerSocket tmp = new ServerSocket(0)) {
            unusedPort = tmp.getLocalPort();
        }

        AuthService auth = new AuthService();
        AuthResult result = auth.authenticate("127.0.0.1", unusedPort, "surya", "pass1234", false, null, null);
        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("Connection refused at 127.0.0.1:" + unusedPort));
    }

    @Test
    void validatesCredentialsLocallyOnRegisterButAllowsShortPasswordOnLogin() throws Exception {
        int unusedPort;
        try (ServerSocket tmp = new ServerSocket(0)) {
            unusedPort = tmp.getLocalPort();
        }

        AuthService auth = new AuthService();

        // Short password on register -> rejected locally without connecting
        AuthResult shortRegPw = auth.authenticate("127.0.0.1", unusedPort, "surya", "short", true, null, null);
        assertFalse(shortRegPw.success());
        assertEquals("Password must be 8 to 72 characters", shortRegPw.errorMessage());

        // Invalid username -> rejected locally without connecting
        AuthResult badUser = auth.authenticate("127.0.0.1", unusedPort, "ab", "pass1234", true, null, null);
        assertFalse(badUser.success());
        assertEquals("Username must be 3 to 30 characters using letters, digits, dot, dash or underscore",
                badUser.errorMessage());

        // Short password on login -> NOT rejected locally, attempts to reach server
        AuthResult shortLoginPw = auth.authenticate("127.0.0.1", unusedPort, "surya", "short", false, null, null);
        assertFalse(shortLoginPw.success());
        assertTrue(shortLoginPw.errorMessage().contains("Connection refused at 127.0.0.1:" + unusedPort));
    }

    @Test
    void showsClearMessageOnTlsClientAgainstPlainServerAndPlainClientAgainstClosedTlsHandshake() throws Exception {
        try (ServerSocket plainServer = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = plainServer.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true)) {
                    // Read raw TLS ClientHello bytes and reply with plaintext before closing
                    s.getInputStream().read();
                    out.println("{\"ok\":false,\"error\":\"UNSUPPORTED_PROTOCOL\",\"message\":\"Plaintext server\"}");
                    Thread.sleep(100);
                } catch (Exception ignored) {
                }
            });
            t.setDaemon(true);
            t.start();

            AuthService auth = new AuthService();
            AuthResult tlsToPlain = auth.authenticate("127.0.0.1", plainServer.getLocalPort(), true, "surya", "pass1234", false, null, null);
            assertFalse(tlsToPlain.success());
            assertTrue(tlsToPlain.errorMessage().contains("Use TLS"), "Got: " + tlsToPlain.errorMessage());
            assertTrue(tlsToPlain.errorMessage().contains("Server does not speak TLS"), "Got: " + tlsToPlain.errorMessage());
        }

        // Plain client against a server that closes immediately before HELLO (e.g. TLS-only server)
        try (ServerSocket closingServer = new ServerSocket(0)) {
            Thread t2 = new Thread(() -> {
                try (Socket s = closingServer.accept()) {
                    // Immediate close without reply
                } catch (Exception ignored) {
                }
            });
            t2.setDaemon(true);
            t2.start();

            AuthService auth = new AuthService();
            AuthResult plainToTls = auth.authenticate("127.0.0.1", closingServer.getLocalPort(), false, "surya", "pass1234", false, null, null);
            assertFalse(plainToTls.success());
            assertTrue(plainToTls.errorMessage().contains("Use TLS"), "Got: " + plainToTls.errorMessage());
        }
    }
}
