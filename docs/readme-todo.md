# README Updates Pending (Phases 2.0–2.V)

Do not edit `README.md` directly until reviewed; add/verify these facts when updating:

## 1. Features per Phase
- **Phase 2.0 (Foundation, Protocol v2, TLS & Hardening):** UTF-8 newline-delimited JSON Protocol v2 (`HELLO` handshake, 64 KB max line `TOO_LONG`), persistent SHA-256 hashed 256-bit session tokens with `RESUME`, idempotent `SEND_MESSAGE` via `clientMsgId`, optional TLS 1.3/1.2 (`server.tls.enabled`, `server.tls.required`), central `CommandRouter` policy enforcement, per-IP connection & rate limiters, bounded outgoing queues, Flyway migrations, exponential-backoff client reconnect (`2s`–`30s`).
- **Phase 2.1 (Rich Messaging & Receipts):** Quoted `replyTo`, `EDIT_MESSAGE`, soft `DELETE_MESSAGE` (`GONE` on deleted), `MARK_DELIVERED` / `MARK_READ` receipt state machine (`SENT` → `DELIVERED` → `READ`), `SET_PRIVACY` (`sendReadReceipts`), throttled `TYPING` with disconnect cleanup, allowlist emoji `REACT`ions.
- **Phase 2.2 (Groups & Roles):** `ADMIN` / `MEMBER` roles with last-admin protection (`LAST_ADMIN`), `SecureRandom` invite codes (`GROUP_INVITE_GET`, `GROUP_INVITE_REGENERATE`, `GROUP_JOIN_BY_CODE`), pinned messages (up to 5, `PIN_LIMIT`), `GROUP_MUTE`, `GROUP_UPDATE_INFO`, join-time-filtered group history.
- **Phase 2.3 (File & Image Attachments):** Dedicated HTTP(S) `FileHttpServer` (`POST /files/upload`, `GET /files/{id}`, `GET /files/{id}/thumb`) with Bearer token auth, magic-byte content validation (PNG, JPEG, PDF, DOCX, TXT), ImageIO re-encoding + 320px thumbnails, zip-bomb & 10 MB streaming size limits, participant-only access control, soft-delete & orphan TTL cleanup.
- **Phase 2.4 (People, Search & Settings):** Symmetric `BLOCK_USER` / `UNBLOCK_USER`, `SEARCH_USERS` & `SEARCH_MESSAGES` (MySQL 8 FULLTEXT + `ESCAPE '!'` LIKE fallback), `SET_CONVERSATION_SETTINGS` (`muted`, `archived`), `UPDATE_PROFILE`, `SET_NOTIFICATION_PREFS`, `CHANGE_PASSWORD`, `LOGOUT_OTHER_SESSIONS`.
- **Phase 2.V (Verification & Hardening):** `V9__backfill_delivered_status.sql` backfilling v1 `delivered=TRUE` DMs to `message_status`; `Validator` length-limit fix (`BAD_REQUEST` instead of `TOO_LONG` for search query, display name, and bio); 100-client TLS load test, security/log-hygiene suite, and server restart recovery suite.

## 2. Setup & Test Commands
- **Build & Test Server:** `mvn test` / `mvn clean package`
- **Build & Test Client:** `mvn -f chat-client/pom.xml test` / `mvn -f chat-client/pom.xml clean package`
- **Run Shaded JARs:** `java -jar target/chat-app-1.0.0-SNAPSHOT.jar` and `java -jar chat-client/target/chat-client-1.0.0-SNAPSHOT.jar`

## 3. Configuration Keys (`src/main/resources/config.properties`)
- **Server & DB:** `server.port` (`9090`), `server.idleTimeoutSeconds` (`60`), `server.outgoingQueueCapacity` (`256`), `db.url`, `db.user`, `db.password`, `db.pool.maxSize` (`10`).
- **Sessions:** `session.tokenTtlDays` (`7`), `session.tokenMaxLifetimeDays` (`30`), `session.maxPerUser` (`5`).
- **TLS:** `server.tls.enabled` (`false`), `server.tls.required` (`false`), `server.tls.port` (`9443`), `server.tls.keystore`, `server.tls.keystorePassword`, `server.tls.protocols` (`TLSv1.3,TLSv1.2`).
- **Validation:** `validation.username.min` (`3`), `validation.username.max` (`30`), `validation.password.min` (`8`), `validation.password.maxBytes` (`72`), `validation.groupName.min` (`3`), `validation.groupName.max` (`50`), `validation.message.max` (`4000`), `validation.history.max` (`200`).
- **Rate Limits:** `ratelimit.login.addressMaxFailures` (`5`), `ratelimit.login.usernameMaxFailures` (`10`), `ratelimit.login.windowSeconds` (`60`), `ratelimit.login.lockoutSeconds` (`60`), `ratelimit.register.addressMaxPerHour` (`5`), `ratelimit.message.ratePerSecond` (`5`), `ratelimit.message.burst` (`10`), `ratelimit.message.abuseMaxRejections` (`50`), `ratelimit.message.abuseWindowSeconds` (`60`), `ratelimit.connection.maxPerAddress` (`20`), `ratelimit.connection.maxUnauthenticatedPerAddress` (`5`), `ratelimit.preauth.maxMalformedLines` (`3`).
- **File HTTP(S):** `file.http.port` (`9091`), `file.storage.dir` (`data/attachments`), `file.maxBytes` (`10485760`), `file.orphanTtlMinutes` (`60`), `file.uploadRatePerMinute` (`10`), `file.maxConcurrentUploadsPerUser` (`2`), `file.http.threads` (`8`).

## 4. TLS Steps
- Generate dev cert: `scripts\generate-cert.bat` (Windows) or `./scripts/generate-cert.sh` (Linux/macOS).
- Enable `server.tls.enabled=true` (and optionally `server.tls.required=true`) with `server.tls.keystore=certs/server.p12`.
- In JavaFX **Settings**, enable **Use TLS**, set port `9443`, and select `certs/server.crt` under **Trusted certificate**.

## 5. Load Test Numbers (`docs/load-test-results.md`)
- 100 concurrent TLS clients against MySQL 8 (`db.pool.maxSize=16`): `2,005` unique acked messages in `3.34 s` (`600.7 msg/s`), send-ack `p50=73.40 ms / p95=531.22 ms / p99=952.54 ms`, recipient-receive (`n=19,977`) `p50=219.20 ms / p95=773.95 ms / p99=951.84 ms`, zero duplicates, zero lost messages, zero leaked sessions/connections.

## 6. Licenses & Attributions
- Server dependencies: `jbcrypt` (ISC/BSD), `mysql-connector-j` (GPLv2 with FOSS exception), `sqlite-jdbc` (Apache 2.0), `HikariCP` (Apache 2.0), `Flyway` (Apache 2.0), `Jackson Databind` (Apache 2.0), `JUnit 5` (EPL 2.0, test scope).
- Client dependencies: `JavaFX 21` (`javafx-controls`, `javafx-fxml`, GPLv2 with Classpath Exception), `Jackson Databind` (Apache 2.0), `JUnit 5` (EPL 2.0, test scope).

## 7. Screenshots Still Missing
- Present in `docs/screenshots/`: `main-dark.png`, `main-light.png`, `group-info-dark.png`, `group-info-light.png`, `phase24-dark.png`, `phase24-light.png`.
- Still missing (referenced in `README.md`): `docs/screenshots/login.png`, `docs/screenshots/groups.png`.

## 8. Test Stability & Search Escaping Notes (Phase 2.4)
- **Non-blocking upload latency check (`Phase23AttachmentsIntegrationTest`):** Measures idle round-trip first, then sends a chat message while a chunked upload is held open on a `CountDownLatch`.
- **Search escaping (`UserDao.searchUsers`, `MessageDao.searchMessages`):** Both MySQL 8 and SQLite use `ESCAPE '!'`; MySQL 8 FULLTEXT falls back to `LIKE ? ESCAPE '!'` when punctuation-only queries strip to empty.
- **Database backup:** `chat_app_before_2_1.sql` remains at project root as a database backup.
