package com.surya.chat;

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

import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatServerIntegrationTest {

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
    void endToEndMessagingOfflineDeliveryAndGroups() throws Exception {
        int port = server.getPort();

        try (Socket s1 = new Socket("127.0.0.1", port);
             BufferedReader in1 = reader(s1);
             PrintWriter out1 = writer(s1)) {

            out1.println("REGISTER|alice|pass1234");
            assertTrue(in1.readLine().startsWith("OK|"));

            out1.println("REGISTER|bob|pass1234");
            assertTrue(in1.readLine().startsWith("OK|"));

            out1.println("LOGIN|alice|pass1234");
            assertTrue(in1.readLine().startsWith("OK|"));

            // Wrong password rejected and connection closed
            try (Socket badPw = new Socket("127.0.0.1", port);
                 BufferedReader badIn = reader(badPw);
                 PrintWriter badOut = writer(badPw)) {
                badOut.println("LOGIN|alice|wrong");
                assertTrue(badIn.readLine().startsWith("ERROR|"));
                assertTrue(badIn.readLine() == null);
            }

            // Duplicate login rejected and connection closed
            try (Socket dup = new Socket("127.0.0.1", port);
                 BufferedReader dupIn = reader(dup);
                 PrintWriter dupOut = writer(dup)) {
                dupOut.println("LOGIN|alice|pass1234");
                assertTrue(dupIn.readLine().startsWith("ERROR|"));
                assertTrue(dupIn.readLine() == null);
            }

            // Message offline bob
            out1.println("MSG|bob|offline hello");
            assertTrue(in1.readLine().startsWith("OK|"));

            // Bob logs in and receives STATUS + offline message
            try (Socket s2 = new Socket("127.0.0.1", port);
                 BufferedReader in2 = reader(s2);
                 PrintWriter out2 = writer(s2)) {
                out2.println("LOGIN|bob|pass1234");
                assertTrue(in2.readLine().startsWith("OK|"));
                assertTrue(in2.readLine().startsWith("MSG|alice|offline hello|"));

                // Alice receives bob's ONLINE presence
                assertTrue(in1.readLine().equals("STATUS|bob|ONLINE"));

                // Online users check
                out1.println("USERS");
                assertTrue(in1.readLine().equals("USERS|alice,bob"));

                // All registered users except self
                out1.println("ALL_USERS");
                assertTrue(in1.readLine().equals("ALL_USERS|bob"));

                // Empty groups list check before creating/joining
                out1.println("GROUPS");
                assertTrue(in1.readLine().equals("GROUPS|"));

                // Group flow
                out1.println("GROUP_CREATE|devs");
                assertTrue(in1.readLine().startsWith("OK|"));

                out2.println("GROUP_JOIN|devs");
                assertTrue(in2.readLine().startsWith("OK|"));

                out2.println("GROUPS");
                assertTrue(in2.readLine().equals("GROUPS|devs"));

                out1.println("GROUP_MSG|devs|welcome");
                assertTrue(in1.readLine().startsWith("OK|"));
                assertTrue(in2.readLine().startsWith("GROUP_MSG|devs|alice|welcome|"));
            }

            // Abrupt or clean disconnect broadcasts OFFLINE
            assertTrue(in1.readLine().equals("STATUS|bob|OFFLINE"));
        }
    }

    private static BufferedReader reader(Socket socket) throws IOException {
        return new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    }

    private static PrintWriter writer(Socket socket) throws IOException {
        return new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
    }
}
