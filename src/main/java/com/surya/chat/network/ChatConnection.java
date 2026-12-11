package com.surya.chat.network;

import java.io.IOException;

/**
 * Transport abstraction for a single client connection on the server.
 */
public interface ChatConnection {

    String readLine() throws IOException;

    void send(String line);

    void close();

    String remoteAddress();

    boolean isSecure();

    default void setReadTimeout(int timeoutMs) throws IOException {
    }

    default void startHandshake() throws IOException {
    }
}
