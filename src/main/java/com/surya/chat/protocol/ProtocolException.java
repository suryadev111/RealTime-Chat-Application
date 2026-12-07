package com.surya.chat.protocol;

/**
 * Thrown when an incoming client line violates the line-based chat protocol.
 */
public class ProtocolException extends Exception {

    public ProtocolException(String message) {
        super(message);
    }
}
