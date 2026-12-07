package com.surya.chat.client.service;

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

    @Test
    void registerThenLoginSucceeds() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true)) {
                    assertEquals("REGISTER|surya|pass1234", in.readLine());
                    out.println("OK|Registered surya");
                    assertEquals("LOGIN|surya|pass1234", in.readLine());
                    out.println("OK|Logged in as surya");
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
                    in.readLine();
                    out.println("ERROR|Invalid username or password");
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
        assertTrue(result.errorMessage().contains("Cannot reach server at 127.0.0.1:" + unusedPort));
    }
}
