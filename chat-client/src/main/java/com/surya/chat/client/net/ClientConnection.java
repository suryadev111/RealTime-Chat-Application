package com.surya.chat.client.net;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Pure TCP socket client with a single daemon reader thread and synchronized writes.
 * Intentionally contains zero JavaFX dependencies; callers must marshal UI updates
 * onto the JavaFX Application Thread via {@code Platform.runLater}.
 */
public class ClientConnection implements AutoCloseable {

    private final Consumer<String> onLineReceived;
    private final Consumer<String> onDisconnected;
    private final AtomicBoolean connected = new AtomicBoolean(false);

    private Socket socket;
    private PrintWriter out;
    private Thread readerThread;

    public ClientConnection(Consumer<String> onLineReceived, Consumer<String> onDisconnected) {
        this.onLineReceived = Objects.requireNonNull(onLineReceived, "onLineReceived must not be null");
        this.onDisconnected = Objects.requireNonNull(onDisconnected, "onDisconnected must not be null");
    }

    /**
     * Opens a TCP connection to the chat server and starts the daemon reader thread.
     */
    public void connect(String host, int port) throws IOException {
        if (connected.get()) {
            throw new IllegalStateException("Already connected");
        }

        Socket tcpSocket = new Socket(host, port);
        PrintWriter writer = new PrintWriter(
                new OutputStreamWriter(tcpSocket.getOutputStream(), StandardCharsets.UTF_8),
                true
        );
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(tcpSocket.getInputStream(), StandardCharsets.UTF_8)
        );

        this.socket = tcpSocket;
        this.out = writer;
        this.connected.set(true);

        this.readerThread = new Thread(() -> readLoop(reader), "chat-client-reader");
        this.readerThread.setDaemon(true);
        this.readerThread.start();
    }

    /**
     * Sends a single protocol line to the server. Synchronized so concurrent callers
     * cannot interleave writes on the socket stream.
     */
    public synchronized void send(String line) {
        if (!connected.get() || out == null) {
            throw new IllegalStateException("Not connected to server");
        }
        out.println(line);
        if (out.checkError()) {
            disconnect("Write error");
        }
    }

    public boolean isConnected() {
        return connected.get();
    }

    @Override
    public void close() {
        disconnect("Client closed");
    }

    private void readLoop(BufferedReader reader) {
        String reason = "Server closed connection";
        try {
            String line;
            while (connected.get() && (line = reader.readLine()) != null) {
                onLineReceived.accept(line);
            }
        } catch (IOException e) {
            if (connected.get()) {
                reason = e.getMessage() != null ? e.getMessage() : "Connection lost";
            }
        } finally {
            disconnect(reason);
        }
    }

    private void disconnect(String reason) {
        if (!connected.compareAndSet(true, false)) {
            return;
        }
        try {
            if (socket != null && !socket.isClosed()) {
                socket.close();
            }
        } catch (IOException ignored) {
        }
        onDisconnected.accept(reason);
    }
}
