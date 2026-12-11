package com.surya.chat.service;

import com.surya.chat.dao.SessionDao;
import com.surya.chat.dao.UserDao;
import com.surya.chat.db.Database;
import com.surya.chat.model.User;
import com.surya.chat.protocol.ErrorCodes;
import com.surya.chat.util.Config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionServiceTest {

    @TempDir
    Path tempDir;

    private static final class MutableClock extends Clock {
        private final AtomicLong millis = new AtomicLong(1_700_000_000_000L);

        void advanceDays(long days) {
            millis.addAndGet(days * 86_400_000L);
        }

        @Override
        public ZoneId getZone() { return ZoneId.of("UTC"); }

        @Override
        public Clock withZone(ZoneId zone) { return this; }

        @Override
        public Instant instant() { return Instant.ofEpochMilli(millis.get()); }
    }

    @Test
    void issuesUniqueTokensStoresOnlyHashSupportsSlidingExpiryMaxLifetimeCapAndRevocation() throws Exception {
        MutableClock clock = new MutableClock();
        Config cfg = Config.builder(0, "jdbc:sqlite:" + tempDir.resolve("sessions.db"), "", "", 1)
                .sessionTokenTtlDays(7)
                .sessionTokenMaxLifetimeDays(30)
                .sessionMaxPerUser(5)
                .build();

        try (Database db = new Database(cfg)) {
            db.migrate();
            UserDao userDao = new UserDao(db);
            SessionDao sessionDao = new SessionDao(db);
            AuthService auth = new AuthService(userDao);
            User alice = auth.register("alice", "pass1234");
            SessionService service = new SessionService(sessionDao, userDao, cfg, clock);

            // 1. Token generation: 256-bit URL-safe Base64, unique, hash-only in DB
            Set<String> tokens = new HashSet<>();
            SessionService.IssuedSession first = null;
            for (int i = 0; i < 6; i++) {
                SessionService.IssuedSession issued = service.issueSession(alice.getId(), "javafx");
                byte[] decoded = Base64.getUrlDecoder().decode(issued.token());
                assertEquals(32, decoded.length);
                assertTrue(tokens.add(issued.token()));
                assertNotEquals(issued.token(), issued.tokenHash());
                assertTrue(sessionDao.findByTokenHash(issued.token()).isEmpty());
                assertTrue(sessionDao.findByTokenHash(issued.tokenHash()).isPresent());
                if (i == 0) {
                    first = issued;
                }
            }

            // 2. Session cap (5) evicted the oldest (first) token
            String firstToken = first.token();
            ServiceException evicted = assertThrows(ServiceException.class, () -> service.resumeSession(firstToken));
            assertEquals(ErrorCodes.INVALID_TOKEN, evicted.getErrorCode());

            // 3. Wrong token rejected
            ServiceException wrong = assertThrows(ServiceException.class, () -> service.resumeSession("wrong-token"));
            assertEquals(ErrorCodes.INVALID_TOKEN, wrong.getErrorCode());

            // 4. Valid token resumes and extends sliding expiry, capped at maxLifetimeDays (30)
            SessionService.IssuedSession active = service.issueSession(alice.getId(), "javafx");
            for (int day = 5; day <= 25; day += 5) {
                clock.advanceDays(5);
                SessionService.ResumeResult step = service.resumeSession(active.token());
                assertEquals("alice", step.user().getUsername());
                assertTrue(step.expiresAt().isAfter(active.expiresAt()));
            }

            // Advance to day 28 -> sliding window (day 28 + 7 = 35) is capped at day 30
            clock.advanceDays(3);
            SessionService.ResumeResult r2 = service.resumeSession(active.token());
            Instant expectedCap = clock.instant().plusSeconds(2 * 86_400L);
            assertEquals(expectedCap, r2.expiresAt());

            // Advance past day 30 -> expired
            clock.advanceDays(3);
            ServiceException maxExpired = assertThrows(ServiceException.class, () -> service.resumeSession(active.token()));
            assertEquals(ErrorCodes.INVALID_TOKEN, maxExpired.getErrorCode());

            // 5. Revocation deletes session
            SessionService.IssuedSession toRevoke = service.issueSession(alice.getId(), "javafx");
            service.revokeSession(toRevoke.tokenHash());
            ServiceException revoked = assertThrows(ServiceException.class, () -> service.resumeSession(toRevoke.token()));
            assertEquals(ErrorCodes.INVALID_TOKEN, revoked.getErrorCode());
        }
    }
}
