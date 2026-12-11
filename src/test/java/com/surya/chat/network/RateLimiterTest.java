package com.surya.chat.network;

import com.surya.chat.util.Config;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RateLimiterTest {

    private static final class MutableClock extends Clock {
        private final AtomicLong millis;

        MutableClock(long startMillis) {
            this.millis = new AtomicLong(startMillis);
        }

        void advanceSeconds(long seconds) {
            millis.addAndGet(seconds * 1000L);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }
    }

    @Test
    void locksOutAfterFiveFailuresFromOneAddressAndResetsOnSuccess() {
        MutableClock clock = new MutableClock(1_000_000L);
        Config cfg = Config.builder(0, "jdbc:sqlite::memory:", "", "", 1).build();
        RateLimiter limiter = new RateLimiter(cfg, clock, false);

        for (int i = 0; i < 4; i++) {
            assertEquals(0, limiter.recordLoginFailure("10.0.0.1", "alice"));
        }
        assertTrue(limiter.recordLoginFailure("10.0.0.1", "alice") > 0);
        assertTrue(limiter.checkLoginLockoutSeconds("10.0.0.1", "alice") > 0);
        // Different address & user is NOT affected by 10.0.0.1 lockout
        assertEquals(0, limiter.checkLoginLockoutSeconds("10.0.0.99", "bob"));

        // Expires after 60s
        clock.advanceSeconds(61);
        assertEquals(0, limiter.checkLoginLockoutSeconds("10.0.0.1", "alice"));

        // Success resets address counter
        for (int i = 0; i < 4; i++) {
            limiter.recordLoginFailure("10.0.0.2", "bob");
        }
        limiter.recordLoginSuccess("10.0.0.2");
        assertEquals(0, limiter.recordLoginFailure("10.0.0.2", "bob"));
    }

    @Test
    void locksOutUsernameAcrossAddressesAfterTenFailures() {
        MutableClock clock = new MutableClock(1_000_000L);
        Config cfg = Config.builder(0, "jdbc:sqlite::memory:", "", "", 1).build();
        RateLimiter limiter = new RateLimiter(cfg, clock, false);

        for (int i = 0; i < 9; i++) {
            assertEquals(0, limiter.recordLoginFailure("10.0.1." + i, "alice"));
        }
        assertTrue(limiter.recordLoginFailure("10.0.1.99", "alice") > 0);
        assertTrue(limiter.checkLoginLockoutSeconds("10.0.2.1", "alice") > 0);
    }

    @Test
    void limitsRegistrationsPerAddressPerHour() {
        MutableClock clock = new MutableClock(1_000_000L);
        Config cfg = Config.builder(0, "jdbc:sqlite::memory:", "", "", 1).build();
        RateLimiter limiter = new RateLimiter(cfg, clock, false);

        for (int i = 0; i < 5; i++) {
            assertEquals(0, limiter.checkAndRecordRegister("10.0.0.5"));
        }
        assertTrue(limiter.checkAndRecordRegister("10.0.0.5") > 0);

        clock.advanceSeconds(3601);
        assertEquals(0, limiter.checkAndRecordRegister("10.0.0.5"));
    }

    @Test
    void enforcesMessageTokenBucketBurstRefillAndAbuseClose() {
        MutableClock clock = new MutableClock(1_000_000L);
        Config cfg = Config.builder(0, "jdbc:sqlite::memory:", "", "", 1).build();
        RateLimiter limiter = new RateLimiter(cfg, clock, false);
        RateLimiter.MessageBucket bucket = limiter.newMessageBucket();

        // Burst of 10 allowed
        for (int i = 0; i < 10; i++) {
            assertTrue(bucket.tryConsume().allowed());
        }
        // 11th rejected without closing
        RateLimiter.MessageDecision rejected = bucket.tryConsume();
        assertFalse(rejected.allowed());
        assertFalse(rejected.shouldClose());
        assertTrue(rejected.retryAfterSeconds() >= 1);

        // Advance 1s -> 5 tokens refilled
        clock.advanceSeconds(1);
        for (int i = 0; i < 5; i++) {
            assertTrue(bucket.tryConsume().allowed());
        }
        assertFalse(bucket.tryConsume().allowed());

        // Trigger repeated abuse close (50 rejections total in 1 minute; 2 already happened)
        for (int i = 0; i < 47; i++) {
            assertFalse(bucket.tryConsume().shouldClose());
        }
        assertTrue(bucket.tryConsume().shouldClose());

        limiter.cleanupExpired();
    }
}
