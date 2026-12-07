package com.surya.chat.client.service;

/**
 * Computes exponential backoff delays (2s, 4s, 8s, 16s, capped at 30s) for reconnect attempts.
 */
public final class ReconnectBackoff {

    public static final int INITIAL_DELAY_SECONDS = 2;
    public static final int MAX_DELAY_SECONDS = 30;
    public static final int MAX_DUPLICATE_LOGIN_RETRIES = 3;

    private ReconnectBackoff() {
    }

    /**
     * Returns the delay in seconds before the given 1-based attempt number.
     */
    public static int delaySecondsForAttempt(int attempt) {
        if (attempt <= 1) {
            return INITIAL_DELAY_SECONDS;
        }
        int shift = Math.min(attempt - 1, 10);
        long delay = (long) INITIAL_DELAY_SECONDS << shift;
        return (int) Math.min(MAX_DELAY_SECONDS, delay);
    }
}
