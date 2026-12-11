package com.surya.chat.network;

import javax.net.ssl.SSLSocket;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * {@link ChatConnection} backed by a TCP {@link Socket} (plain or {@link SSLSocket})
 * with a bounded per-connection outgoing queue and dedicated writer thread.
 */
public final class TcpChatConnection implements ChatConnection {

    private static final Logger LOGGER = Logger.getLogger(TcpChatConnection.class.getName());
    private static final String CLOSE_SENTINEL = "\0__CLOSE__";

    private final Socket socket;
    private final String remoteAddress;
    private final boolean secure;
    private final BufferedReader reader;
    private final PrintWriter writer;
    private final BlockingQueue<String> outgoingQueue;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Thread writerThread;

    public TcpChatConnection(Socket socket, int outgoingQueueCapacity) throws IOException {
        this.socket = socket;
        this.remoteAddress = socket.getInetAddress() != null
                ? socket.getInetAddress().getHostAddress()
                : "unknown";
        this.secure = socket instanceof SSLSocket;
        this.reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        this.writer = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
        this.outgoingQueue = new LinkedBlockingQueue<>(Math.max(1, outgoingQueueCapacity));
        this.writerThread = new Thread(this::writeLoop, "chat-conn-writer-" + remoteAddress);
        this.writerThread.setDaemon(true);
        this.writerThread.start();
    }

    @Override
    public String readLine() throws IOException {
        return reader.readLine();
    }

    @Override
    public void send(String line) {
        if (closed.get() || line == null) {
            return;
        }
        if (!outgoingQueue.offer(line)) {
            LOGGER.warning("Outgoing queue full for " + remoteAddress + "; closing slow connection");
            forceClose();
        }
    }

    private void writeLoop() {
        try {
            while (true) {
                String line = outgoingQueue.take();
                if (line == CLOSE_SENTINEL) {
                    break;
                }
                writer.println(line);
                if (writer.checkError()) {
                    break;
                }
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            closeSocketQuietly();
        }
    }

    @Override
    public void setReadTimeout(int timeoutMs) throws IOException {
        socket.setSoTimeout(timeoutMs);
    }

    @Override
    public void startHandshake() throws IOException {
        if (socket instanceof SSLSocket sslSocket) {
            sslSocket.startHandshake();
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (outgoingQueue.offer(CLOSE_SENTINEL)) {
            try {
                writerThread.join(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        writerThread.interrupt();
        closeSocketQuietly();
    }

    private void forceClose() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        writerThread.interrupt();
        closeSocketQuietly();
    }

    private void closeSocketQuietly() {
        try {
            if (!socket.isClosed()) {
                socket.close();
            }
        } catch (IOException ignored) {
        }
    }

    @Override
    public String remoteAddress() {
        return remoteAddress;
    }

    @Override
    public boolean isSecure() {
        return secure;
    }
}
