package com.surya.chat.network;

import com.surya.chat.util.Config;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Thread-safe in-memory rate limiters with injectable {@link Clock} and periodic cleanup.
 */
public final class RateLimiter implements AutoCloseable {

    public record MessageDecision(boolean allowed, boolean shouldClose, long retryAfterSeconds) {
        public static MessageDecision allow() {
            return new MessageDecision(true, false, 0);
        }

        public static MessageDecision reject(long retryAfterSeconds) {
            return new MessageDecision(false, false, Math.max(1L, retryAfterSeconds));
        }

        public static MessageDecision close(long retryAfterSeconds) {
            return new MessageDecision(false, true, Math.max(1L, retryAfterSeconds));
        }
    }

    private final Clock clock;
    private final int loginAddressMaxFailures;
    private final int loginUsernameMaxFailures;
    private final long loginWindowMillis;
    private final long loginLockoutMillis;
    private final int registerAddressMaxPerHour;
    private final double messageRatePerSecond;
    private final double messageBurst;
    private final int messageAbuseMaxRejections;
    private final long messageAbuseWindowMillis;
    private final int fileUploadRatePerMinute;

    private final ConcurrentHashMap<String, FailureWindow> loginFailuresByAddress = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, FailureWindow> loginFailuresByUser = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, FailureWindow> resumeFailuresByAddress = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, SlidingWindow> registerByAddress = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, SlidingWindow> inviteJoinByAddress = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Object, SlidingWindow> inviteJoinByConnection = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, SlidingWindow> fileUploadByAddress = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, SlidingWindow> fileUploadByUser = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, SlidingWindow> searchByUser = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, SlidingWindow> blockByUser = new ConcurrentHashMap<>();
    private final ScheduledExecutorService cleanupScheduler;

    public RateLimiter(Config config) {
        this(config, Clock.systemUTC(), true);
    }

    public RateLimiter(Config config, Clock clock, boolean startCleanupScheduler) {
        this.clock = clock;
        this.loginAddressMaxFailures = config.getLoginAddressMaxFailures();
        this.loginUsernameMaxFailures = config.getLoginUsernameMaxFailures();
        this.loginWindowMillis = config.getLoginWindowSeconds() * 1000L;
        this.loginLockoutMillis = config.getLoginLockoutSeconds() * 1000L;
        this.registerAddressMaxPerHour = config.getRegisterAddressMaxPerHour();
        this.messageRatePerSecond = config.getMessageRatePerSecond();
        this.messageBurst = config.getMessageBurst();
        this.messageAbuseMaxRejections = config.getMessageAbuseMaxRejections();
        this.messageAbuseWindowMillis = config.getMessageAbuseWindowSeconds() * 1000L;
        this.fileUploadRatePerMinute = config.getFileUploadRatePerMinute();

        if (startCleanupScheduler) {
            this.cleanupScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "rate-limiter-cleanup");
                t.setDaemon(true);
                return t;
            });
            this.cleanupScheduler.scheduleAtFixedRate(this::cleanupExpired, 60, 60, TimeUnit.SECONDS);
        } else {
            this.cleanupScheduler = null;
        }
    }

    /**
     * Returns remaining lockout seconds if either address or username is locked out, or {@code 0}.
     */
    public long checkLoginLockoutSeconds(String remoteAddress, String username) {
        long now = clock.millis();
        long addrRemaining = remainingLockoutSeconds(loginFailuresByAddress.get(remoteAddress), now);
        long userRemaining = remainingLockoutSeconds(loginFailuresByUser.get(username), now);
        return Math.max(addrRemaining, userRemaining);
    }

    /**
     * Records a failed login attempt. Returns lockout seconds if a lockout was triggered, else {@code 0}.
     */
    public long recordLoginFailure(String remoteAddress, String username) {
        long now = clock.millis();
        long addrLock = loginFailuresByAddress
                .computeIfAbsent(remoteAddress, k -> new FailureWindow())
                .recordFailure(now, loginWindowMillis, loginAddressMaxFailures, loginLockoutMillis);
        long userLock = loginFailuresByUser
                .computeIfAbsent(username, k -> new FailureWindow())
                .recordFailure(now, loginWindowMillis, loginUsernameMaxFailures, loginLockoutMillis);
        return Math.max(addrLock, userLock);
    }

    /**
     * Resets the address-level login failure counter upon successful login.
     */
    public void recordLoginSuccess(String remoteAddress) {
        loginFailuresByAddress.remove(remoteAddress);
    }

    public long checkResumeLockoutSeconds(String remoteAddress) {
        return remainingLockoutSeconds(resumeFailuresByAddress.get(remoteAddress), clock.millis());
    }

    public long recordResumeFailure(String remoteAddress) {
        return resumeFailuresByAddress
                .computeIfAbsent(remoteAddress, k -> new FailureWindow())
                .recordFailure(clock.millis(), loginWindowMillis, loginAddressMaxFailures, loginLockoutMillis);
    }

    public void recordResumeSuccess(String remoteAddress) {
        resumeFailuresByAddress.remove(remoteAddress);
    }

    /**
     * Checks and records a registration attempt for {@code remoteAddress}.
     * Returns {@code 0} if allowed, or {@code retryAfterSeconds > 0} if rate-limited.
     */
    public long checkAndRecordRegister(String remoteAddress) {
        long now = clock.millis();
        return registerByAddress
                .computeIfAbsent(remoteAddress, k -> new SlidingWindow())
                .tryAcquire(now, 3_600_000L, registerAddressMaxPerHour);
    }

    public long checkAndRecordInviteJoin(String remoteAddress, Object connectionKey) {
        long now = clock.millis();
        long addrRetry = inviteJoinByAddress
                .computeIfAbsent(remoteAddress, k -> new SlidingWindow())
                .tryAcquire(now, 60_000L, 5);
        if (addrRetry > 0) {
            return addrRetry;
        }
        if (connectionKey != null) {
            return inviteJoinByConnection
                    .computeIfAbsent(connectionKey, k -> new SlidingWindow())
                    .tryAcquire(now, 60_000L, 5);
        }
        return 0;
    }

    public long checkAndRecordFileUpload(int userId, String remoteAddress) {
        long now = clock.millis();
        long userRetry = fileUploadByUser
                .computeIfAbsent(userId, k -> new SlidingWindow())
                .tryAcquire(now, 60_000L, fileUploadRatePerMinute);
        if (userRetry > 0) {
            return userRetry;
        }
        if (remoteAddress != null) {
            return fileUploadByAddress
                    .computeIfAbsent(remoteAddress, k -> new SlidingWindow())
                    .tryAcquire(now, 60_000L, fileUploadRatePerMinute);
        }
        return 0;
    }

    public long checkAndRecordSearch(int userId) {
        return searchByUser
                .computeIfAbsent(userId, k -> new SlidingWindow())
                .tryAcquire(clock.millis(), 60_000L, 30);
    }

    public long checkAndRecordBlock(int userId) {
        return blockByUser
                .computeIfAbsent(userId, k -> new SlidingWindow())
                .tryAcquire(clock.millis(), 60_000L, 30);
    }

    public MessageBucket newMessageBucket() {
        return new MessageBucket(messageRatePerSecond, messageBurst);
    }

    public MessageBucket newReceiptBucket() {
        return new MessageBucket(20.0, 20.0);
    }

    /**
     * Removes expired windows and lockouts from memory.
     */
    public void cleanupExpired() {
        long now = clock.millis();
        pruneFailureMap(loginFailuresByAddress, now, loginWindowMillis);
        pruneFailureMap(loginFailuresByUser, now, loginWindowMillis);
        pruneFailureMap(resumeFailuresByAddress, now, loginWindowMillis);
        Iterator<ConcurrentHashMap.Entry<String, SlidingWindow>> it = registerByAddress.entrySet().iterator();
        while (it.hasNext()) {
            SlidingWindow w = it.next().getValue();
            if (w.isEmptyAt(now, 3_600_000L)) {
                it.remove();
            }
        }
    }

    private static void pruneFailureMap(ConcurrentHashMap<String, FailureWindow> map, long now, long windowMs) {
        Iterator<ConcurrentHashMap.Entry<String, FailureWindow>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().isExpired(now, windowMs)) {
                it.remove();
            }
        }
    }

    private static long remainingLockoutSeconds(FailureWindow window, long now) {
        if (window == null) {
            return 0;
        }
        return window.remainingLockoutSeconds(now);
    }

    @Override
    public void close() {
        if (cleanupScheduler != null) {
            cleanupScheduler.shutdownNow();
        }
    }

    public final class MessageBucket {
        private final double ratePerSecond;
        private final double burst;
        private double tokens;
        private long lastRefillMillis;
        private final Deque<Long> rejections = new ArrayDeque<>();

        private MessageBucket(double ratePerSecond, double burst) {
            this.ratePerSecond = ratePerSecond;
            this.burst = burst;
            this.tokens = burst;
            this.lastRefillMillis = clock.millis();
        }

        public synchronized MessageDecision tryConsume() {
            long now = clock.millis();
            long elapsedMs = Math.max(0L, now - lastRefillMillis);
            if (elapsedMs > 0 && ratePerSecond > 0) {
                double added = (elapsedMs / 1000.0) * ratePerSecond;
                tokens = Math.min(burst, tokens + added);
                lastRefillMillis = now;
            }

            if (tokens >= 1.0) {
                tokens -= 1.0;
                return MessageDecision.allow();
            }

            long cutoff = now - messageAbuseWindowMillis;
            while (!rejections.isEmpty() && rejections.peekFirst() <= cutoff) {
                rejections.pollFirst();
            }
            rejections.addLast(now);

            long retryAfter = ratePerSecond > 0
                    ? Math.max(1L, (long) Math.ceil((1.0 - tokens) / ratePerSecond))
                    : 1L;
            if (rejections.size() >= messageAbuseMaxRejections) {
                return MessageDecision.close(retryAfter);
            }
            return MessageDecision.reject(retryAfter);
        }
    }

    private static final class FailureWindow {
        private final Deque<Long> timestamps = new ArrayDeque<>();
        private long lockedUntilMillis;

        synchronized long remainingLockoutSeconds(long now) {
            if (lockedUntilMillis <= now) {
                return 0;
            }
            return Math.max(1L, (long) Math.ceil((lockedUntilMillis - now) / 1000.0));
        }

        synchronized long recordFailure(long now, long windowMs, int maxFailures, long lockoutMs) {
            long cutoff = now - windowMs;
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.pollFirst();
            }
            timestamps.addLast(now);
            if (timestamps.size() >= maxFailures) {
                lockedUntilMillis = Math.max(lockedUntilMillis, now + lockoutMs);
                return Math.max(1L, (long) Math.ceil((lockedUntilMillis - now) / 1000.0));
            }
            return 0;
        }

        synchronized boolean isExpired(long now, long windowMs) {
            long cutoff = now - windowMs;
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.pollFirst();
            }
            return timestamps.isEmpty() && lockedUntilMillis <= now;
        }
    }

    private static final class SlidingWindow {
        private final Deque<Long> timestamps = new ArrayDeque<>();

        synchronized long tryAcquire(long now, long windowMs, int maxCount) {
            long cutoff = now - windowMs;
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxCount) {
                long oldest = timestamps.peekFirst();
                long retryMs = Math.max(1000L, (oldest + windowMs) - now);
                return (long) Math.ceil(retryMs / 1000.0);
            }
            timestamps.addLast(now);
            return 0;
        }

        synchronized boolean isEmptyAt(long now, long windowMs) {
            long cutoff = now - windowMs;
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.pollFirst();
            }
            return timestamps.isEmpty();
        }
    }
}
