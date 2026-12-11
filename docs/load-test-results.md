# Load & Concurrency Test Results (Phase 2.V)

Executed by `LoadConcurrencyIntegrationTest#hundredConcurrentClientsLoadAndConcurrencyTest` (`src/test/java/com/surya/chat/LoadConcurrencyIntegrationTest.java`, test sources only — not packaged in the production JAR).

## Test Configuration & Environment

- **Transport:** TLS (`TLSv1.3`, `TLSv1.2`) with generated PKCS12 server keystore (`RSA 2048`) and HTTPS file server (`FileHttpServer`).
- **Database:** MySQL 8.0 (temporary schema `chat_app_load_test_*`, Flyway V1–V9, HikariCP `db.pool.maxSize=16`).
- **Workload:**
  - `100` simultaneous TLS clients (`loaduser_000` .. `loaduser_099`) connected, registered, and logged in concurrently.
  - `5` groups of `20` members each (`loadgrp_0` .. `loadgrp_4`) + `50` direct-message pairs.
  - `20` messages per client (`10` DM + `10` group) = `2,000` text messages + `5` attachment messages = **`2,005` unique acknowledged messages**.
  - `200` duplicate `SEND_MESSAGE` retries using existing `clientMsgId`s (all returned the original `messageId`).
  - `10` clients disconnected mid-run and reconnected via TLS + `RESUME` using their persisted session tokens.
  - Mixed traffic: `10` clients sending `TYPING`, `10` sending `REACT`, `20` sending `MARK_DELIVERED` + `MARK_READ`, and `5` uploading PNG attachments over HTTPS (`POST /files/upload`).
- **Config Overrides for Single-Host (`127.0.0.1`) Load Test** *(production defaults in `Config.java` / `config.properties.example` were NOT weakened)*:
  - `ratelimit.connection.maxPerAddress`: `200` (default `20`)
  - `ratelimit.connection.maxUnauthenticatedPerAddress`: `200` (default `5`)
  - `ratelimit.register.addressMaxPerHour`: `500` (default `5`)
  - `ratelimit.message.ratePerSecond`: `50` (default `5`)
  - `ratelimit.message.burst`: `50` (default `10`)
  - `file.uploadRatePerMinute`: `50` (default `10`)
  - `db.pool.maxSize`: `16` (default `10`)

## Measured Metrics

| Metric | Observed Value |
| --- | --- |
| Concurrent TLS clients | `100` |
| Total unique acknowledged messages | `2,005` |
| Elapsed send phase duration | `3.34 s` |
| Throughput | `600.7 msg/s` |
| Send-Ack latency (p50 / p95 / p99) | `73.40 ms` / `531.22 ms` / `952.54 ms` |
| Recipient-Receive latency (`n = 19,977` live deliveries) (p50 / p95 / p99) | `219.20 ms` / `773.95 ms` / `951.84 ms` |
| JVM thread count (baseline / peak / final) | `17` / `429` / `128` *(server uses `Executors.newCachedThreadPool()` with 60s idle TTL; `0` `chat-writer-*` threads leaked)* |
| Heap used (before / after) | `7.3 MB` / `40.5 MB` |
| HikariCP pool (peak active / final active / final idle / final total) | `16` / `0` / `16` / `16` |

## Invariants Verified & Asserted

- **Zero duplicate messages:** `SELECT sender_id, client_msg_id, COUNT(*) ... HAVING COUNT(*) > 1` returned `0` rows.
- **Zero lost acknowledged messages:** Total rows in `messages` (`2,005`) matched total unique acknowledged sends (`2,005`); all `5` group histories (`200` messages each) and sampled DM histories returned complete, strictly ascending `messageId` ordering.
- **Receipt consistency:** `deliveredCount` and `readCount` returned in `HISTORY` matched `message_status` table aggregates.
- **No deadlocks & no server errors:** `ThreadMXBean.findDeadlockedThreads() == null` and `0` `SEVERE` log records.
- **Clean disconnect & resource release:** After all `100` clients disconnected, `SessionRegistry.size() == 0`, `HikariPoolMXBean.getActiveConnections() == 0`, and `chat-writer-*` thread count `== 0`.
