package com.surya.chat.client.net;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientConnectionTest {

    @Test
    void sendsReceivesAndNotifiesOnDisconnect() throws Exception {
        BlockingQueue<String> receivedLines = new LinkedBlockingQueue<>();
        CountDownLatch disconnected = new CountDownLatch(1);

        try (ServerSocket server = new ServerSocket(0)) {
            Thread serverThread = new Thread(() -> {
                try (Socket client = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8), true)) {
                    String line = in.readLine();
                    out.println("OK|echo:" + line);
                } catch (Exception ignored) {
                }
            }, "test-echo-server");
            serverThread.start();

            ClientConnection conn = new ClientConnection(receivedLines::add, reason -> disconnected.countDown());
            conn.connect("127.0.0.1", server.getLocalPort());
            assertTrue(conn.isConnected());

            conn.send("USERS");
            assertEquals("OK|echo:USERS", receivedLines.poll(3, TimeUnit.SECONDS));
            assertTrue(disconnected.await(3, TimeUnit.SECONDS));
            assertFalse(conn.isConnected());
        }
    }
}
