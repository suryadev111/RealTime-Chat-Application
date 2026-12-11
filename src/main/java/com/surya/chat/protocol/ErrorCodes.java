package com.surya.chat.protocol;

/**
 * Stable machine-readable error codes for Protocol v2 responses.
 */
public final class ErrorCodes {

    private ErrorCodes() {
    }

    public static final String BAD_REQUEST = "BAD_REQUEST";
    public static final String UNAUTHENTICATED = "UNAUTHENTICATED";
    public static final String INVALID_CREDENTIALS = "INVALID_CREDENTIALS";
    public static final String INVALID_TOKEN = "INVALID_TOKEN";
    public static final String ALREADY_LOGGED_IN = "ALREADY_LOGGED_IN";
    public static final String USER_EXISTS = "USER_EXISTS";
    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String NOT_A_MEMBER = "NOT_A_MEMBER";
    public static final String NOT_OWNER = "NOT_OWNER";
    public static final String GONE = "GONE";
    public static final String FORBIDDEN = "FORBIDDEN";
    public static final String BLOCKED = "BLOCKED";
    public static final String WRONG_PASSWORD = "WRONG_PASSWORD";
    public static final String WEAK_PASSWORD = "WEAK_PASSWORD";
    public static final String RATE_LIMITED = "RATE_LIMITED";
    public static final String GROUP_EXISTS = "GROUP_EXISTS";
    public static final String NOT_ADMIN = "NOT_ADMIN";
    public static final String LAST_ADMIN = "LAST_ADMIN";
    public static final String INVALID_CODE = "INVALID_CODE";
    public static final String PIN_LIMIT = "PIN_LIMIT";
    public static final String TOO_LONG = "TOO_LONG";
    public static final String FILE_TOO_LARGE = "FILE_TOO_LARGE";
    public static final String UNSUPPORTED_TYPE = "UNSUPPORTED_TYPE";
    public static final String INVALID_FILE = "INVALID_FILE";
    public static final String EMPTY_FILE = "EMPTY_FILE";
    public static final String UNAUTHORIZED = "UNAUTHORIZED";
    public static final String UNSUPPORTED_PROTOCOL = "UNSUPPORTED_PROTOCOL";
    public static final String INTERNAL = "INTERNAL";
}
