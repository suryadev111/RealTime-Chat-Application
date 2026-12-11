package com.surya.chat.service;

/**
 * Domain exception carrying a Protocol v2 {@code error} code alongside a human-readable message.
 * Extends {@link IllegalArgumentException} for clean compatibility with unit tests.
 */
public class ServiceException extends IllegalArgumentException {

    private final String errorCode;

    public ServiceException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
