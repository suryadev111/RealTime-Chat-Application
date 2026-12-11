package com.surya.chat.protocol;

/**
 * Thrown when an incoming JSON line violates Protocol v2 framing, schema, or field rules.
 */
public class ProtocolException extends Exception {

    private final String errorCode;
    private final String requestId;

    public ProtocolException(String message) {
        this(ErrorCodes.BAD_REQUEST, message, null);
    }

    public ProtocolException(String errorCode, String message) {
        this(errorCode, message, null);
    }

    public ProtocolException(String errorCode, String message, String requestId) {
        super(message);
        this.errorCode = errorCode;
        this.requestId = requestId;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getRequestId() {
        return requestId;
    }
}
