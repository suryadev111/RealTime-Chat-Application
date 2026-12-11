package com.surya.chat.service;

import com.surya.chat.dao.SessionDao;
import com.surya.chat.dao.SessionDao.SessionRecord;
import com.surya.chat.dao.UserDao;
import com.surya.chat.model.User;
import com.surya.chat.protocol.ErrorCodes;
import com.surya.chat.util.Config;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Issues, validates, refreshes, and revokes opaque 256-bit session tokens.
 * Only SHA-256 hashes of tokens are stored in the database.
 */
public class SessionService {

    public record IssuedSession(String token, String tokenHash, Instant expiresAt) {
    }

    public record ResumeResult(User user, String tokenHash, Instant expiresAt) {
    }

    private final SessionDao sessionDao;
    private final UserDao userDao;
    private final SecureRandom secureRandom = new SecureRandom();
    private final Clock clock;
    private final int tokenTtlDays;
    private final int tokenMaxLifetimeDays;
    private final int maxSessionsPerUser;

    public SessionService(SessionDao sessionDao, UserDao userDao, Config config) {
        this(sessionDao, userDao, config, Clock.systemUTC());
    }

    public SessionService(SessionDao sessionDao, UserDao userDao, Config config, Clock clock) {
        this.sessionDao = sessionDao;
        this.userDao = userDao;
        this.clock = clock;
        this.tokenTtlDays = Math.max(1, config.getSessionTokenTtlDays());
        this.tokenMaxLifetimeDays = Math.max(this.tokenTtlDays, config.getSessionTokenMaxLifetimeDays());
        this.maxSessionsPerUser = Math.max(1, config.getSessionMaxPerUser());
    }

    public IssuedSession issueSession(int userId, String deviceLabel) throws SQLException {
        byte[] raw = new byte[32];
        secureRandom.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        String tokenHash = sha256Hex(token);
        Instant now = clock.instant();
        Instant expiresAt = now.plus(Duration.ofDays(tokenTtlDays));

        sessionDao.insert(tokenHash, userId, now, expiresAt, deviceLabel);
        sessionDao.enforceUserSessionCap(userId, maxSessionsPerUser);
        return new IssuedSession(token, tokenHash, expiresAt);
    }

    public Optional<User> validateToken(String rawToken) throws SQLException {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        String computedHash = sha256Hex(rawToken);
        Optional<SessionRecord> found = sessionDao.findByTokenHash(computedHash);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        SessionRecord record = found.get();
        if (!MessageDigest.isEqual(
                computedHash.getBytes(StandardCharsets.US_ASCII),
                record.tokenHash().getBytes(StandardCharsets.US_ASCII))) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        Instant maxExpiry = record.createdAt().plus(Duration.ofDays(tokenMaxLifetimeDays));
        if (now.isAfter(record.expiresAt()) || now.isAfter(maxExpiry)) {
            sessionDao.deleteByTokenHash(record.tokenHash());
            return Optional.empty();
        }
        return userDao.findById(record.userId());
    }

    public ResumeResult resumeSession(String rawToken) throws SQLException {
        if (rawToken == null || rawToken.isBlank()) {
            throw new ServiceException(ErrorCodes.INVALID_TOKEN, "Your session expired, please log in again.");
        }
        String computedHash = sha256Hex(rawToken);
        Optional<SessionRecord> found = sessionDao.findByTokenHash(computedHash);
        if (found.isEmpty()) {
            throw new ServiceException(ErrorCodes.INVALID_TOKEN, "Your session expired, please log in again.");
        }

        SessionRecord record = found.get();
        if (!MessageDigest.isEqual(
                computedHash.getBytes(StandardCharsets.US_ASCII),
                record.tokenHash().getBytes(StandardCharsets.US_ASCII))) {
            throw new ServiceException(ErrorCodes.INVALID_TOKEN, "Your session expired, please log in again.");
        }

        Instant now = clock.instant();
        Instant maxExpiry = record.createdAt().plus(Duration.ofDays(tokenMaxLifetimeDays));
        if (now.isAfter(record.expiresAt()) || now.isAfter(maxExpiry)) {
            sessionDao.deleteByTokenHash(record.tokenHash());
            throw new ServiceException(ErrorCodes.INVALID_TOKEN, "Your session expired, please log in again.");
        }

        User user = userDao.findById(record.userId())
                .orElseThrow(() -> new ServiceException(ErrorCodes.INVALID_TOKEN, "Your session expired, please log in again."));

        Instant slidingExpiry = now.plus(Duration.ofDays(tokenTtlDays));
        Instant nextExpiry = slidingExpiry.isAfter(maxExpiry) ? maxExpiry : slidingExpiry;
        sessionDao.updateExpiryAndLastSeen(record.tokenHash(), nextExpiry, now);
        return new ResumeResult(user, record.tokenHash(), nextExpiry);
    }

    public void revokeSession(String tokenHash) throws SQLException {
        if (tokenHash != null && !tokenHash.isBlank()) {
            sessionDao.deleteByTokenHash(tokenHash);
        }
    }

    public int cleanupExpiredSessions() throws SQLException {
        return sessionDao.deleteExpired(clock.instant());
    }

    public static String sha256Hex(String token) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
