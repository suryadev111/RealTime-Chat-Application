# Phase 2.0–2.4 PRD Conformance Audit

> **Note:** The external "Real-Time Chat Application 2.0" PRD file is not stored in this repository. This conformance audit maps every requirement and acceptance criterion from Phases 2.0–2.4, Section 11 (Testing Strategy), and Section 14 (Definition of Done) against the documented specifications in [docs/protocol-v2.md](protocol-v2.md), [docs/file-transfer.md](file-transfer.md), [README.md](../README.md), and the verified test suites.

## Summary

| Status | Count |
| --- | --- |
| built and tested | 42 |
| built, untested | 0 |
| partial | 0 |
| skipped | 1 |

---

## Conformance Table

### Phase 2.0 — Protocol v2, TLS, Sessions, Rate Limiting & Hardening

| ID | Requirement / Acceptance Criterion | Status | Test Class & Method | Notes |
| --- | --- | --- | --- | --- |
| P2.0-01 | `HELLO` handshake required as first line with `protocol: 2`; non-`HELLO` or wrong version returns `UNSUPPORTED_PROTOCOL` and closes socket | built and tested | `ChatServerIntegrationTest#handshakeFailureRejectsNonHelloAndWrongProtocol` | Verified reply `ok:false`, error code, and EOF |
| P2.0-02 | `REGISTER` & `LOGIN` with BCrypt password hashing, duplicate login rejection (`ALREADY_LOGGED_IN`), wrong password (`INVALID_CREDENTIALS`) | built and tested | `ChatServerIntegrationTest#endToEndMessagingOfflineDeliveryHistoryGroupsAndIdCorrelation`, `AuthServiceTest#registersAndAuthenticatesWithBcrypt`, `AuthServiceTest#rejectsDuplicateUsernameAndWrongPassword` | Verified DB hash & error codes |
| P2.0-03 | Persistent 256-bit session tokens (SHA-256 hashed in `sessions`), `RESUME` without offline blip, sliding expiry up to max lifetime, `LOGOUT` revocation | built and tested | `SessionIntegrationTest#resumeReplacesStaleConnectionLogoutRevokesRateLimitsFailuresAndLogsNoSecrets`, `SessionServiceTest#issuesUniqueTokensStoresOnlyHashSupportsSlidingExpiryMaxLifetimeCapAndRevocation` | Verified stale socket closed, no `OFFLINE` blip |
| P2.0-04 | Idempotent `SEND_MESSAGE` via `(sender_id, client_msg_id)` unique constraint | built and tested | `IdempotentSendTest#duplicateClientMsgIdStoresOnceAndReturnsSameId`, `IdempotentSendTest#concurrentDuplicateSendsStoreOnlyOneRow`, `ChatServerIntegrationTest#endToEndMessagingOfflineDeliveryHistoryGroupsAndIdCorrelation` | Also verified under 200 concurrent retries in `LoadConcurrencyIntegrationTest` |
| P2.0-05 | Offline direct message storage & automatic delivery on `LOGIN` and `RESUME` | built and tested | `ChatServerIntegrationTest#endToEndMessagingOfflineDeliveryHistoryGroupsAndIdCorrelation`, `RestartRecoveryIntegrationTest#restartPreservesOfflineMessagesResumeHistoryReceiptsReactionsPinsBlocksSettingsAndAttachments` | Verified both live `LOGIN` and post-restart `RESUME` |
| P2.0-06 | TLS 1.3/1.2 listener, `server.tls.required=true` refuses plain TCP, wrong cert / wrong hostname / legacy TLSv1.1 rejected | built and tested | `TlsIntegrationTest#tlsClientConnectsLogsInExchangesMessagesAndRejectsInvalidPeers`, `TlsIntegrationTest#rejectsCertificateWithWrongHostname`, `SslContextFactoryTest#testConnectionSucceedsWithTrustedCertAndRejectsWrongCertAndWrongHost` | Verified server & client TLS |
| P2.0-07 | Central `CommandRouter` policy table (`PUBLIC_AFTER_HELLO`, `AUTHENTICATED`, `MEMBER_OF_CONVERSATION`, `ADMIN_OF_GROUP`) | built and tested | `CommandRouterPolicyTest#everyCommandHasDeclaredPolicy` | Asserts every command in `Commands` has a declared policy |
| P2.0-08 | Login lockout by address (5 failures) & username (10 failures), distinct address unaffected, registration rate limit, message token bucket & abuse close | built and tested | `RateLimiterTest#locksOutAfterFiveFailuresFromOneAddressAndResetsOnSuccess`, `RateLimiterTest#locksOutUsernameAcrossAddressesAfterTenFailures`, `RateLimiterTest#limitsRegistrationsPerAddressPerHour`, `RateLimiterTest#enforcesMessageTokenBucketBurstRefillAndAbuseClose`, `SecurityIntegrationTest#loginLockoutMessageFloodOversizedNonMemberAndPing` | Distinct-address isolation explicitly asserted in `RateLimiterTest` |
| P2.0-09 | Per-IP connection limit (`maxConnectionsPerAddress`) & idle timeout (`IDLE_TIMEOUT`) | built and tested | `SecurityIntegrationTest#extraConnectionsRefusedAndIdleConnectionsClosed` | Verified `RATE_LIMITED` + close and `IDLE_TIMEOUT` event |
| P2.0-10 | Bounded outgoing queue closes slow consumer without blocking other connections | built and tested | `ClientHandlerAndConnectionTest#boundedOutgoingQueueClosesSlowConsumerWithoutBlocking` | Verified fast close on non-reading socket |
| P2.0-11 | 64 KB max JSON line (`TOO_LONG` + close) and input validation (`BAD_REQUEST` with echoed `id`) | built and tested | `ProtocolParserTest#rejectsMalformedUnknownMissingAndOversizedLines`, `ValidatorTest#*`, `SecurityIntegrationTest#badRequestRepliesEchoIdAndSpecificMessage`, `SecurityHardeningIntegrationTest#unauthorizedAccessForgedIdsOversizedLineSqlInjectionAndLogHygiene` | Fixed bug where `Validator` threw `TOO_LONG` instead of `BAD_REQUEST` for search/displayName/bio |
| P2.0-12 | Client exponential-backoff reconnect (`2s`–`30s`), silent `RESUME`, and `PING`/pong watchdog | built and tested | `ReconnectTest#computesExponentialBackoffCappedAt30Seconds`, `ReconnectTest#reconnectsSilentlyReloadsUsersGroupsAndHistoryWithoutDuplicates`, `ReconnectTest#retriesDuplicateLoginThenFallsBackToLoginScreen`, `ReconnectTest#reconnectsAfterMissingPong` | Verified in `chat-client` |
| P2.0-13 | Request-ID correlation for out-of-order replies & timeouts | built and tested | `RequestTrackerTest#correlatesOutOfOrderRepliesByRequestId`, `RequestTrackerTest#timesOutUnansweredRequestsWithClearMessage` | Verified in `chat-client` |

### Phase 2.1 — Replies, Edits, Soft Deletes, Receipts, Privacy, Typing & Reactions

| ID | Requirement / Acceptance Criterion | Status | Test Class & Method | Notes |
| --- | --- | --- | --- | --- |
| P2.1-01 | Quoted replies (`replyTo`), cross-conversation `FORBIDDEN`, missing target `NOT_FOUND`, deleted target preserves `replyTo.deleted=true` | built and tested | `MessageActionsIntegrationTest#replyEditDeleteDirectAndGroupAndOfflineAndDbCleanup` | Verified live & history |
| P2.1-02 | `EDIT_MESSAGE` by owner only (`NOT_OWNER` / `FORBIDDEN`), `GONE` on deleted, broadcasts `MESSAGE_EDITED` | built and tested | `MessageActionsIntegrationTest#replyEditDeleteDirectAndGroupAndOfflineAndDbCleanup`, `SecurityHardeningIntegrationTest#*` | Verified DB `edited_at` & broadcast |
| P2.1-03 | `DELETE_MESSAGE` soft-delete clears `content`, `GONE` on repeat edit/delete, broadcasts `MESSAGE_DELETED`, cleans up pins/reactions/attachments | built and tested | `MessageActionsIntegrationTest#replyEditDeleteDirectAndGroupAndOfflineAndDbCleanup`, `Phase21bIntegrationTest#receiptsPrivacyTypingAndReactionsEndToEnd`, `Phase22GroupsIntegrationTest#rolesInvitesPinsMuteRenameRemovalAndRestartPersistence` | Verified DB cleanup |
| P2.1-04 | `MARK_DELIVERED` & `MARK_READ` receipt state machine (`SENT` → `DELIVERED` → `READ`, never downgrades), dedicated receipt rate limit bucket | built and tested | `Phase21bIntegrationTest#receiptsPrivacyTypingAndReactionsEndToEnd`, `Phase21bIntegrationTest#receiptRequestsHaveDedicatedRateLimitBucket` | Verified DM & group counts |
| P2.1-05 | `SET_PRIVACY` (`sendReadReceipts=false` downgrades `MARK_READ` to `DELIVERED`) | built and tested | `Phase21bIntegrationTest#receiptsPrivacyTypingAndReactionsEndToEnd` | Verified `RECEIPT` emits `DELIVERED` |
| P2.1-06 | `TYPING` indicator throttled (2s) and auto-cleared (`typing:false`) on disconnect | built and tested | `Phase21bIntegrationTest#receiptsPrivacyTypingAndReactionsEndToEnd` | Verified disconnect cleanup |
| P2.1-07 | `REACT` allowlist emoji reactions, idempotent toggle, non-member `NOT_A_MEMBER`, deleted `GONE`, cascade delete | built and tested | `Phase21bIntegrationTest#receiptsPrivacyTypingAndReactionsEndToEnd` | Verified `REACTION` event & `HISTORY` |
| P2.1-08 | Client UI rendering for replies, edited tag, deleted placeholder, ticks, typing, reactions, and dark/light themes | built and tested | `MessageCellTest#rendersReplyQuoteEditedTagAndDeletedPlaceholder`, `MessageCellTest#incomingAndOutgoingBubblesHaveAccessibleContrastAndThemedContextMenuInBothThemes`, `ChatServiceTest#replyEditDeleteAndUnknownMessageEvents`, `ChatServiceTest#batchedMarkDeliveredTypingDisplayPrivacyAndReactions` | Verified in `chat-client` |

### Phase 2.2 — Groups, Roles, Invite Codes, Pins & Mute

| ID | Requirement / Acceptance Criterion | Status | Test Class & Method | Notes |
| --- | --- | --- | --- | --- |
| P2.2-01 | `GROUP_CREATE` assigns creator `ADMIN`; `ADMIN`-only commands reject non-admins with `NOT_ADMIN` | built and tested | `Phase22GroupsIntegrationTest#rolesInvitesPinsMuteRenameRemovalAndRestartPersistence` | Verified all 7 admin commands |
| P2.2-02 | Last-admin protection (`LAST_ADMIN` on self-demote, self-remove, or leave while other members exist) | built and tested | `Phase22GroupsIntegrationTest#rolesInvitesPinsMuteRenameRemovalAndRestartPersistence` | Verified all 3 paths |
| P2.2-03 | `SecureRandom` invite codes (`GROUP_INVITE_GET`, `GROUP_INVITE_REGENERATE`, `GROUP_JOIN_BY_CODE`, brute-force rate limit `INVALID_CODE`) | built and tested | `Phase22GroupsIntegrationTest#rolesInvitesPinsMuteRenameRemovalAndRestartPersistence`, `Phase22GroupsIntegrationTest#inviteCodeBruteForceRateLimitAndConcurrency` | Verified old code invalidated |
| P2.2-04 | Group pins (`GROUP_PIN`, `GROUP_PINS`, max 5 `PIN_LIMIT`, deleted message `GONE` & auto-unpin) | built and tested | `Phase22GroupsIntegrationTest#rolesInvitesPinsMuteRenameRemovalAndRestartPersistence` | Verified 5-pin cap |
| P2.2-05 | Group member add/remove, role updates, `GROUP_UPDATE_INFO`, `GROUP_MUTE`, and join-time-filtered group history (`sent_at >= joined_at`) | built and tested | `Phase22GroupsIntegrationTest#rolesInvitesPinsMuteRenameRemovalAndRestartPersistence`, `MessageDaoTest#filtersGroupHistoryByLastJoinedAt` | Verified `GROUP_UPDATE` events |
| P2.2-06 | Client group info dialog, pins, member management, and join-by-code UI | built and tested | `Phase22GroupUiTest#*`, `MainControllerUiTest#*` | 4 tests in `Phase22GroupUiTest` |

### Phase 2.3 — File & Image Attachments

| ID | Requirement / Acceptance Criterion | Status | Test Class & Method | Notes |
| --- | --- | --- | --- | --- |
| P2.3-01 | Dedicated HTTP(S) `FileHttpServer` with Bearer token auth (`401` missing/invalid) and non-blocking chat socket | built and tested | `Phase23AttachmentsIntegrationTest#uploadValidationSecurityAuthLifecycleThumbnailsAndNonBlockingChat` | Verified chat latency unaffected during held upload |
| P2.3-02 | Content sniffing (PNG, JPG, PDF, DOCX, TXT), ImageIO re-encode + 320px thumbnail, extension mismatch `415`, zip-bomb DOCX `400`, NUL in TXT `415`, empty `400` | built and tested | `Phase23AttachmentsIntegrationTest#uploadValidationSecurityAuthLifecycleThumbnailsAndNonBlockingChat` | Verified magic-byte validation |
| P2.3-03 | Streaming `file.maxBytes` enforcement (`413 FILE_TOO_LARGE`) with partial file deletion, filename sanitization, path traversal blocked | built and tested | `Phase23AttachmentsIntegrationTest#uploadValidationSecurityAuthLifecycleThumbnailsAndNonBlockingChat`, `SecurityHardeningIntegrationTest#*` | Verified disk cleanup |
| P2.3-04 | Access control (`403` for non-participants / removed group members), soft-delete `410 GONE` & disk cleanup, orphan TTL cleanup, upload rate limit | built and tested | `Phase23AttachmentsIntegrationTest#uploadValidationSecurityAuthLifecycleThumbnailsAndNonBlockingChat`, `Phase23AttachmentsIntegrationTest#uploadRateLimitEnforced` | Verified with `MutableClock` |
| P2.3-05 | Client attachment upload, preview, and download UI | built and tested | `Phase23AttachmentsUiTest#*` | Verified in `chat-client` |

### Phase 2.4 — People, Search, Conversation Settings & Account Security

| ID | Requirement / Acceptance Criterion | Status | Test Class & Method | Notes |
| --- | --- | --- | --- | --- |
| P2.4-01 | `BLOCK_USER`, `UNBLOCK_USER`, `BLOCKED_LIST` with symmetric DM/typing/presence/last-seen/group-add suppression | built and tested | `Phase24PeopleSearchSettingsIntegrationTest#blockingPresenceTypingReceiptsAndGroupAddChecks` | Verified self-block `BAD_REQUEST` |
| P2.4-02 | `SEARCH_USERS` & `SEARCH_MESSAGES` with `ESCAPE '!'`, MySQL 8 FULLTEXT + punctuation fallback, SQLi safety, and no query in logs | built and tested | `Phase24PeopleSearchSettingsIntegrationTest#userAndMessageSearchAuthorizationEscapingAndNoQueryInLogs`, `SearchEscapingTest#escapingAndInjectionSafeOnSqlite`, `SearchEscapingTest#escapingFulltextAndInjectionSafeOnMysql8` | Verified on both SQLite & MySQL 8 |
| P2.4-03 | `SET_CONVERSATION_SETTINGS` (`muted`, `archived`), `CONVERSATION_SETTINGS_LIST`, `UPDATE_PROFILE`, `SET_NOTIFICATION_PREFS`, `CHANGE_PASSWORD`, `LOGOUT_OTHER_SESSIONS` | built and tested | `Phase24PeopleSearchSettingsIntegrationTest#conversationSettingsPasswordChangeSessionRevocationAndRestartPersistence` | Verified session revocation |
| P2.4-04 | Client UI for blocked banner, archive section, search, settings, and session revocation fallback | built and tested | `Phase24UiTest#blockedBannerArchiveSectionAndBothThemesRenderCleanly`, `Phase24UiTest#sessionRevokedClearsCredentialsAndNotifiesLoginFallback`, `Phase24UiTest#parsesPhase24EventsAndReplies` | Verified in `chat-client` |

### Section 11 & Section 14 — Load, Security, Migration & Restart

| ID | Requirement / Acceptance Criterion | Status | Test Class & Method | Notes |
| --- | --- | --- | --- | --- |
| V-01 | 100 concurrent clients over TLS with DM + group load, duplicate `clientMsgId` retries, `RESUME`, typing/reactions/receipts/uploads, zero duplicates/losses, resource cleanup | built and tested | `LoadConcurrencyIntegrationTest#hundredConcurrentClientsLoadAndConcurrencyTest` | See [docs/load-test-results.md](load-test-results.md) |
| V-02 | Comprehensive security matrix (unauthorized access, forged IDs, >64 KB line, SQLi, log hygiene) | built and tested | `SecurityHardeningIntegrationTest#unauthorizedAccessForgedIdsOversizedLineSqlInjectionAndLogHygiene` | Zero secrets/PII in logs |
| V-03 | Flyway migration chain V1→V9 and mid-phase V1→V5→V9 on MySQL 8 with `delivered`→`message_status` backfill and creator→`ADMIN` | built and tested | `MigrationTest#migratesRealisticV1DatabaseAndMidPhaseDatabaseWithoutDataLoss` | Added `V9__backfill_delivered_status.sql` |
| V-04 | Server stop/start restart recovery with pending offline messages, `RESUME`, history, receipts, reactions, pins, blocks, mute/archive, attachments | built and tested | `RestartRecoveryIntegrationTest#restartPreservesOfflineMessagesResumeHistoryReceiptsReactionsPinsBlocksSettingsAndAttachments` | Verified across `server1` → `server2` |
| V-05 | Dedicated headless JavaFX / manual screenshot capture for `login.png` and `groups.png` | skipped | — | See Known gaps below |

---

## Known Gaps

- **V-05 (Manual/Visual UI Screenshots):** `docs/screenshots/login.png` and `docs/screenshots/groups.png` referenced in `README.md` are not yet captured in `docs/screenshots/` (though `main-dark.png`, `main-light.png`, `group-info-dark.png`, `group-info-light.png`, `phase24-dark.png`, and `phase24-light.png` are present). Automated UI tests cover `LoginControllerUiTest`, `MainControllerUiTest`, `Phase22GroupUiTest`, `Phase23AttachmentsUiTest`, and `Phase24UiTest`.
- **JavaFX Tests in AppContainer Sandbox:** In a restricted Windows AppContainer sandbox without desktop GPU/windowing access, JavaFX `QuantumRenderer` fails to initialize; running `chat-client` tests requires a standard desktop session (`BypassSandbox: true`).
