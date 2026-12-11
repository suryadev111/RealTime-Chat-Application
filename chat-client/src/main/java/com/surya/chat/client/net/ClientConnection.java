package com.surya.chat.client.net;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.BufferedReader;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.ConnectException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertPathBuilderException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Pure TCP socket client with a single daemon reader thread and synchronized writes.
 * Intentionally contains zero JavaFX dependencies; callers must marshal UI updates
 * onto the JavaFX Application Thread via {@code Platform.runLater}.
 */
public class ClientConnection implements AutoCloseable {

    private static final Logger LOGGER = Logger.getLogger(ClientConnection.class.getName());

    private final Consumer<String> onLineReceived;
    private final Consumer<String> onDisconnected;
    private final AtomicBoolean connected = new AtomicBoolean(false);

    private Socket socket;
    private PrintWriter out;
    private Thread readerThread;
    private volatile String tlsProtocol;

    public ClientConnection(Consumer<String> onLineReceived, Consumer<String> onDisconnected) {
        this.onLineReceived = Objects.requireNonNull(onLineReceived, "onLineReceived must not be null");
        this.onDisconnected = Objects.requireNonNull(onDisconnected, "onDisconnected must not be null");
    }

    public void connect(String host, int port) throws IOException {
        connect(host, port, false, null, null);
    }

    public void connect(String host, int port, boolean useTls) throws IOException {
        connect(host, port, useTls, null, null);
    }

    public void connect(String host, int port, boolean useTls, String trustedCertPath) throws IOException {
        connect(host, port, useTls, trustedCertPath, null);
    }

    /**
     * Opens a TCP (optionally TLS-wrapped) connection to the chat server and starts the daemon reader thread.
     */
    public void connect(
            String host,
            int port,
            boolean useTls,
            String trustedCertPath,
            SSLSocketFactory customSslFactory) throws IOException {
        if (connected.get()) {
            throw new IllegalStateException("Already connected");
        }

        Socket tcpSocket;
        if (useTls) {
            SSLSocketFactory factory;
            if (customSslFactory != null) {
                factory = customSslFactory;
            } else {
                SSLContext sslContext = SslContextFactory.create(trustedCertPath);
                factory = sslContext.getSocketFactory();
            }

            SSLSocket sslSocket;
            try {
                sslSocket = (SSLSocket) factory.createSocket(host, port);
            } catch (ConnectException e) {
                throw new IOException("Connection refused at " + host + ":" + port + ". Make sure the server is running.", e);
            }

            SSLParameters params = sslSocket.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");
            sslSocket.setSSLParameters(params);

            try {
                sslSocket.startHandshake();
            } catch (SSLException e) {
                LOGGER.warning("TLS connection failed: " + e.getClass().getName());
                try {
                    sslSocket.close();
                } catch (IOException ignored) {
                }
                throw new IOException(classifySslError(e), e);
            }
            this.tlsProtocol = sslSocket.getSession().getProtocol();
            tcpSocket = sslSocket;
        } else {
            this.tlsProtocol = null;
            try {
                tcpSocket = new Socket(host, port);
            } catch (ConnectException e) {
                throw new IOException("Connection refused at " + host + ":" + port + ". Make sure the server is running.", e);
            }
        }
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

    public String getTlsProtocol() {
        return tlsProtocol;
    }

    static String classifySslError(SSLException e) {
        StringBuilder all = new StringBuilder();
        Throwable cur = e;
        boolean hasCertPathError = false;
        boolean hasCertValidityError = false;
        boolean hasEof = false;
        while (cur != null) {
            if (cur instanceof CertPathBuilderException) {
                hasCertPathError = true;
            }
            if (cur instanceof CertificateExpiredException || cur instanceof CertificateNotYetValidException) {
                hasCertValidityError = true;
            }
            if (cur instanceof EOFException) {
                hasEof = true;
            }
            if (cur.getMessage() != null) {
                all.append(cur.getMessage().toLowerCase()).append(' ');
            }
            cur = cur.getCause();
        }
        String text = all.toString();
        if (hasCertValidityError || text.contains("expired") || text.contains("notafter") || text.contains("notbefore")) {
            return "Server certificate has expired or is not yet valid.";
        }
        if (text.contains("no subject alternative") || text.contains("no name matching") || text.contains("hostname")) {
            return "Certificate does not match the host.";
        }
        if (hasCertPathError || text.contains("pkix") || text.contains("unable to find valid certification path")
                || text.contains("trustanchors") || text.contains("certificate unknown")) {
            return "Certificate not trusted. Add the server's certificate in Settings -> Trusted certificate.";
        }
        if (hasEof || text.contains("unrecognized ssl") || text.contains("plaintext")
                || text.contains("record version") || text.contains("remote host terminated the handshake")) {
            return "Server does not speak TLS. Turn off 'Use TLS' in Settings or check the TLS port.";
        }
        return "TLS handshake failed (" + e.getClass().getSimpleName() + ").";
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
