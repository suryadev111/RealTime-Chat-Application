# Protocol v2 Specification

Protocol v2 uses newline-delimited JSON objects over TCP (UTF-8 encoded, terminated by `\n`).

## Wire Format Rules

- **Encoding**: UTF-8, one JSON object per line, `\n`-terminated.
- **Maximum Line Length**: 64 KB (`65536` bytes UTF-8). Lines exceeding this limit receive an `ok: false` reply with `"error": "TOO_LONG"` and the server closes the connection.
- **Request IDs**: Client requests carry a non-empty string `"id"` and `"type"`. Server replies echo the same `"id"` and include `"ok": true` or `"ok": false`.
- **Events**: Server-initiated push notifications carry `"event"` and have no `"id"`.
- **Conversations**: Named `"user:<username>"` for direct messages or `"group:<groupName>"` for group chats.
- **Timestamps**: ISO-8601 UTC strings (e.g. `"2026-12-07T09:15:30Z"`).
- **Message IDs**: JSON numbers (`BIGINT` primary keys from `messages.id`).

---

## Handshake

The first line on every connection **must** be `HELLO` with `"protocol": 2`. The server enforces a 10-second handshake timeout.

- **Request**:
  ```json
  {"id":"1","type":"HELLO","protocol":2,"client":"javafx"}
  ```
- **Success Reply**:
  ```json
  {"id":"1","ok":true,"protocol":2}
  ```
- **Failure Reply** (wrong protocol, invalid JSON, or non-`HELLO` first line):
  ```json
  {"ok":false,"error":"UNSUPPORTED_PROTOCOL","message":"Expected HELLO with protocol 2."}
  ```
  The server immediately closes the connection after sending `UNSUPPORTED_PROTOCOL`.

---

## Requests and Replies

### `REGISTER`
Creates a new user account and issues a 256-bit session token (stored only as its SHA-256 hash).
- **Request**:
  ```json
  {"id":"2","type":"REGISTER","username":"alice","password":"secret"}
  ```
- **Reply**:
  ```json
  {"id":"2","ok":true,"username":"alice","token":"...","expiresAt":"2026-12-14T09:15:30Z"}
  ```

### `LOGIN`
Authenticates an existing user, issues a 256-bit session token, broadcasts online status, and delivers any offline direct messages as `MESSAGE` events.
- **Request**:
  ```json
  {"id":"3","type":"LOGIN","username":"alice","password":"secret"}
  ```
- **Reply**:
  ```json
  {"id":"3","ok":true,"username":"alice","token":"...","expiresAt":"2026-12-14T09:15:30Z"}
  ```

### `RESUME`
Resumes an existing session after `HELLO` using an in-memory session token, extending its sliding expiry (up to `session.tokenMaxLifetimeDays`) and replacing any stale live connection for that user without an offline blip.
- **Request**:
  ```json
  {"id":"3b","type":"RESUME","token":"<opaque-token>"}
  ```
- **Reply**:
  ```json
  {"id":"3b","ok":true,"username":"alice","expiresAt":"2026-12-14T09:20:00Z"}
  ```

### `LOGOUT`
Logs the user out cleanly; the server replies and closes the connection.
- **Request**:
  ```json
  {"id":"4","type":"LOGOUT"}
  ```
- **Reply**:
  ```json
  {"id":"4","ok":true}
  ```

### `USERS`
Lists currently online usernames.
- **Request**:
  ```json
  {"id":"5","type":"USERS"}
  ```
- **Reply**:
  ```json
  {"id":"5","ok":true,"users":["alice","bob"]}
  ```

### `ALL_USERS`
Lists all registered usernames (online and offline).
- **Request**:
  ```json
  {"id":"6","type":"ALL_USERS"}
  ```
- **Reply**:
  ```json
  {"id":"6","ok":true,"users":["alice","bob","charlie"]}
  ```

### `GROUPS`
Lists groups the authenticated user belongs to, along with per-group role, description, and mute flag.
- **Request**:
  ```json
  {"id":"7","type":"GROUPS"}
  ```
- **Reply**:
  ```json
  {"id":"7","ok":true,"groups":["team"],"groupDetails":[{"id":1,"name":"team","description":null,"role":"ADMIN","muted":false}]}
  ```

### `SEND_MESSAGE`
Sends a direct or group message.
- `clientMsgId` (UUID string, max 36 chars) is optional; when provided, duplicate sends by the same sender are idempotent and return the original `messageId` and `sentAt`.
- `replyTo` (positive integer `messageId`) is optional; when provided, the referenced message must exist in the same conversation and be visible to the sender (`NOT_FOUND` or `FORBIDDEN` otherwise). Replying to a soft-deleted message is allowed.
- **Request**:
  ```json
  {"id":"8","type":"SEND_MESSAGE","conversation":"user:bob","text":"Hello!","clientMsgId":"550e8400-e29b-41d4-a716-446655440000","replyTo":41}
  ```
- **Reply**:
  ```json
  {"id":"8","ok":true,"messageId":42,"sentAt":"2026-12-07T09:15:30Z"}
  ```

### `EDIT_MESSAGE`
Edits an existing message sent by the caller.
- Requires `MEMBER_OF_CONVERSATION` access and counts toward the message rate limit.
- Only the original sender may edit (`NOT_OWNER` otherwise). Editing a deleted message returns `GONE`. Identical text is a no-op (`{"id":"...","ok":true}`).
- **Request**:
  ```json
  {"id":"8b","type":"EDIT_MESSAGE","messageId":42,"text":"Hello (updated)!"}
  ```
- **Reply**:
  ```json
  {"id":"8b","ok":true}
  ```

### `DELETE_MESSAGE`
Soft-deletes an existing message sent by the caller (`deleted_at` is set and stored `content` is cleared).
- Requires `MEMBER_OF_CONVERSATION` access and counts toward the message rate limit.
- Only the original sender may delete (`NOT_OWNER` otherwise). Deleting an already deleted message returns `GONE`.
- **Request**:
  ```json
  {"id":"8c","type":"DELETE_MESSAGE","messageId":42}
  ```
- **Reply**:
  ```json
  {"id":"8c","ok":true}
  ```

### `HISTORY`
Fetches message history for a conversation, ordered oldest first. Messages include `"edited": true|false`, `"deleted": true|false` (with `"text": null` when deleted), optional `"replyTo"` metadata (`messageId`, `from`, `preview`, `deleted`), `"reactions": [{"emoji","count","mine","users"}]` sorted by first use, and for the requester's own messages: `"status"` (`"sent"|"delivered"|"read"`) in direct chats or `"deliveredCount"`, `"readCount"`, `"memberCount"` in groups.
- **Request**:
  ```json
  {"id":"9","type":"HISTORY","conversation":"group:team","limit":50}
  ```
- **Reply**:
  ```json
  {"id":"9","ok":true,"messages":[{"messageId":10,"from":"alice","text":"hi","sentAt":"2026-12-07T09:10:00Z","edited":false,"deleted":false},{"messageId":11,"from":"bob","text":"hey!","sentAt":"2026-12-07T09:11:00Z","edited":true,"deleted":false,"replyTo":{"messageId":10,"from":"alice","preview":"hi","deleted":false}}]}
  ```

### `GROUP_CREATE`
Creates a new group and joins the creator to it.
- **Request**:
  ```json
  {"id":"10","type":"GROUP_CREATE","name":"team"}
  ```
- **Reply**:
  ```json
  {"id":"10","ok":true}
  ```

### `GROUP_JOIN`
Joins an existing group.
- **Request**:
  ```json
  {"id":"11","type":"GROUP_JOIN","name":"team"}
  ```
- **Reply**:
  ```json
  {"id":"11","ok":true}
  ```

### `GROUP_LEAVE`
Leaves a group the user is a member of. If the caller is the last `ADMIN` and other members remain, returns `LAST_ADMIN`. If the last `ADMIN` is also the sole remaining member, leaving succeeds and **deletes** the group.
- **Request**:
  ```json
  {"id":"12","type":"GROUP_LEAVE","name":"team"}
  ```
- **Reply**:
  ```json
  {"id":"12","ok":true}
  ```

### `GROUP_SET_ROLE`
Promotes or demotes a group member (`ADMIN_OF_GROUP`). Cannot demote the last admin (`LAST_ADMIN`).
- **Request**:
  ```json
  {"id":"12f","type":"GROUP_SET_ROLE","group":"team","user":"bob","role":"ADMIN"}
  ```
- **Reply**:
  ```json
  {"id":"12f","ok":true}
  ```

### `GROUP_ADD_MEMBER` / `GROUP_REMOVE_MEMBER`
Adds or removes a user (`ADMIN_OF_GROUP`). Adding an already-joined member is idempotent. Adding a blocked user returns `FORBIDDEN` (blocking enforcement arrives in Phase 2.4). Removing the last admin returns `LAST_ADMIN`.
- **Request**:
  ```json
  {"id":"12g","type":"GROUP_ADD_MEMBER","group":"team","user":"bob"}
  ```
- **Reply**:
  ```json
  {"id":"12g","ok":true}
  ```

### `GROUP_MEMBERS`
Lists members of a group (`MEMBER_OF_CONVERSATION`), including their role and live online status.
- **Request**:
  ```json
  {"id":"12h","type":"GROUP_MEMBERS","group":"team"}
  ```
- **Reply**:
  ```json
  {"id":"12h","ok":true,"group":"team","members":[{"user":"alice","role":"ADMIN","online":true},{"user":"bob","role":"MEMBER","online":false}]}
  ```

### `GROUP_INVITE_GET` / `GROUP_INVITE_REGENERATE`
Fetches or regenerates the group's 12-character `SecureRandom` invite code (`ADMIN_OF_GROUP`). Regenerating invalidates the previous code and broadcasts `GROUP_UPDATE` (`kind: "INVITE_REGENERATED"`) without exposing the code.
- **Reply**:
  ```json
  {"id":"12i","ok":true,"group":"team","code":"K7M9P2X4Q8R5"}
  ```

### `GROUP_JOIN_BY_CODE`
Joins a group using its invite code (`AUTHENTICATED`). Rate-limited to 5 attempts per minute per connection and per IP address. Unknown or invalidated codes return `INVALID_CODE`. Joining an already-joined group is idempotent.
- **Request**:
  ```json
  {"id":"12j","type":"GROUP_JOIN_BY_CODE","code":"K7M9P2X4Q8R5"}
  ```
- **Reply**:
  ```json
  {"id":"12j","ok":true,"groupId":1,"group":"team","description":null}
  ```

### `GROUP_PIN` / `GROUP_PINS`
`GROUP_PIN` (`ADMIN_OF_GROUP`) pins or unpins a non-deleted message in the group (max 5 pins per group -> `PIN_LIMIT`; deleted messages -> `GONE`). `GROUP_PINS` (`MEMBER_OF_CONVERSATION`) lists pinned messages newest-first.
- **Requests**:
  ```json
  {"id":"12k","type":"GROUP_PIN","group":"team","messageId":42,"on":true}
  {"id":"12l","type":"GROUP_PINS","group":"team"}
  ```
- **Pins Reply**:
  ```json
  {"id":"12l","ok":true,"group":"team","pins":[{"messageId":42,"sender":"alice","preview":"Hello","pinnedBy":"alice","pinnedAt":"2026-12-08T10:00:00Z"}]}
  ```

### `GROUP_MUTE`
Sets per-user mute state for a group (`MEMBER_OF_CONVERSATION`). Muted groups still receive, store, and receipt messages; the client suppresses sound and unread badge counts.
- **Request**:
  ```json
  {"id":"12m","type":"GROUP_MUTE","group":"team","muted":true}
  ```

### `GROUP_UPDATE_INFO`
Updates group `name` and/or `description` (`ADMIN_OF_GROUP`). Renaming preserves message history, pins, and memberships under the group's ID and broadcasts `GROUP_UPDATE` (`kind: "INFO_CHANGED"`, `oldName`, `name`, `description`) so clients update `"group:<name>"` in place.
- **Request**:
  ```json
  {"id":"12n","type":"GROUP_UPDATE_INFO","group":"team","name":"core-team","description":"Core engineering"}
  ```

### `MARK_DELIVERED`
Acknowledges delivery of up to 100 message IDs received from other users.
- Policy: `MEMBER_OF_CONVERSATION` per message (if any ID belongs to a conversation the caller is not in, the request is rejected with `FORBIDDEN`; own, deleted, or missing IDs are ignored).
- Rate-limited by a dedicated receipt bucket (`20/sec` per connection).
- Upserts `DELIVERED` in `message_status` without downgrading `READ`.
- **Request**:
  ```json
  {"id":"12a","type":"MARK_DELIVERED","messageIds":[41,42]}
  ```
- **Reply**:
  ```json
  {"id":"12a","ok":true}
  ```

### `MARK_READ`
Marks all non-deleted messages in `conversation` with `id <= upToMessageId` not sent by the caller as `READ` (which also implies `DELIVERED`).
- Policy: `MEMBER_OF_CONVERSATION`, rate-limited by the receipt bucket (`20/sec`).
- If the reader's `sendReadReceipts` setting is `false`, `MARK_READ` still upserts `DELIVERED` (sending `DELIVERED` receipts if not yet delivered) and does not create `READ` rows or `READ` receipts.
- **Request**:
  ```json
  {"id":"12b","type":"MARK_READ","conversation":"user:alice","upToMessageId":42}
  ```
- **Reply**:
  ```json
  {"id":"12b","ok":true}
  ```

### `SET_PRIVACY`
Updates the caller's per-user `sendReadReceipts` preference (default `true`). Note: this setting applies per user (not per conversation) and is symmetric only for display (other users' read receipts are still hidden/shown per their own preference).
- Policy: `AUTHENTICATED`.
- **Request**:
  ```json
  {"id":"12c","type":"SET_PRIVACY","sendReadReceipts":false}
  ```
- **Reply**:
  ```json
  {"id":"12c","ok":true}
  ```

### `TYPING`
Sends an ephemeral typing indicator to other online participants in `conversation`.
- Policy: `MEMBER_OF_CONVERSATION`. Not persisted and never queued for offline users.
- `typing=true` is throttled per connection/conversation to at most once every 2 seconds (extras are dropped silently); `typing=false` is always accepted.
- If no update arrives within 6 seconds of `typing=true`, or when the connection closes, the server broadcasts `typing=false`.
- **Request**:
  ```json
  {"id":"12d","type":"TYPING","conversation":"user:bob","typing":true}
  ```
- **Reply**:
  ```json
  {"id":"12d","ok":true}
  ```

### `REACT`
Toggles an emoji reaction on a non-deleted message.
- Policy: `MEMBER_OF_CONVERSATION`, rate-limited by the message bucket.
- `emoji` must be in the configured allowlist (`👍`, `❤️`, `😂`, `😮`, `😢`, `🙏`); otherwise `BAD_REQUEST`. Deleted messages return `GONE`. Idempotent (adding an existing reaction or removing a missing one returns `ok:true` without broadcasting).
- **Request**:
  ```json
  {"id":"12e","type":"REACT","messageId":42,"emoji":"👍","on":true}
  ```
- **Reply**:
  ```json
  {"id":"12e","ok":true}
  ```

### `PING`
Heartbeat request allowed any time after `HELLO` (before or after login).
- **Request**:
  ```json
  {"id":"13","type":"PING"}
  ```
- **Reply**:
  ```json
  {"id":"13","ok":true}
  ```

---

## Server-Initiated Events

### `MESSAGE`
Pushed to recipients for live direct/group messages and offline messages delivered upon login.
- For direct messages, `conversation` is `"user:<sender>"` as seen by the recipient.
- For group messages, `conversation` is `"group:<name>"`.
- Includes `edited`, `deleted` (`text` is `null` if deleted), and optional `replyTo`.
```json
{"event":"MESSAGE","messageId":42,"conversation":"user:alice","from":"alice","text":"Hello!","sentAt":"2026-12-07T09:15:30Z","edited":false,"deleted":false,"replyTo":{"messageId":41,"from":"bob","preview":"Hey","deleted":false}}
```

### `MESSAGE_EDITED`
Broadcast to online participants (including other sessions/participants in the conversation) when a message is edited.
```json
{"event":"MESSAGE_EDITED","conversation":"group:team","messageId":42,"text":"Hello (updated)!","editedAt":"2026-12-07T09:16:00Z"}
```

### `MESSAGE_DELETED`
Broadcast to online participants when a message is soft-deleted.
```json
{"event":"MESSAGE_DELETED","conversation":"group:team","messageId":42,"deletedAt":"2026-12-07T09:17:00Z"}
```

### `RECEIPT`
Sent to the message sender when a recipient's delivery or read status changes.
- Direct messages (batched per request):
  ```json
  {"event":"RECEIPT","conversation":"user:bob","messageIds":[41,42],"status":"READ"}
  ```
- Group messages (per affected message, excluding the sender and departed members from counts):
  ```json
  {"event":"RECEIPT","conversation":"group:team","messageId":123,"deliveredCount":2,"readCount":1,"memberCount":4}
  ```

### `TYPING`
Sent to other online participants when a user starts or stops typing (`conversation` is `"user:<sender>"` for direct chats, `"group:<name>"` for groups).
```json
{"event":"TYPING","conversation":"user:bob","user":"bob","typing":true}
```

### `REACTION`
Broadcast to all online participants when a reaction is added or removed.
```json
{"event":"REACTION","conversation":"group:team","messageId":42,"user":"alice","emoji":"👍","on":true}
```

### `GROUP_UPDATE`
Broadcast to group members (and to the removed/departed user on `MEMBER_REMOVED`/`MEMBER_LEFT` so their client can close the chat) when group state changes. `kind` is one of `MEMBER_ADDED`, `MEMBER_REMOVED`, `MEMBER_LEFT`, `ROLE_CHANGED`, `INFO_CHANGED`, `PINS_CHANGED`, `INVITE_REGENERATED`. Invite codes are never included in `GROUP_UPDATE` events.
```json
{"event":"GROUP_UPDATE","group":"team","kind":"ROLE_CHANGED","user":"bob","role":"ADMIN"}
{"event":"GROUP_UPDATE","group":"core-team","kind":"INFO_CHANGED","user":"alice","oldName":"team","name":"core-team","description":"Core engineering"}
```

### `STATUS`
Broadcast when a user comes online or goes offline.
```json
{"event":"STATUS","user":"bob","online":false}
```

### `IDLE_TIMEOUT`
Sent right before the server closes a connection that sent no incoming line within `server.idleTimeoutSeconds` (default `60` seconds).
```json
{"event":"IDLE_TIMEOUT"}
```

---

## Error Codes

Failure replies have `"ok": false`, `"error": "<CODE>"`, and `"message": "<human-readable details>"`, echoing `"id"` when a valid request `"id"` was parsed.

| Code | Meaning | Example |
| :--- | :--- | :--- |
| `BAD_REQUEST` | Malformed JSON, unknown `type`, or invalid/missing fields (keeps connection open after handshake). | `{"id":"13","ok":false,"error":"BAD_REQUEST","message":"Unknown command type: PING"}` |
| `UNAUTHENTICATED` | Protected command sent before `LOGIN` or `REGISTER`. | `{"id":"14","ok":false,"error":"UNAUTHENTICATED","message":"Please login first."}` |
| `INVALID_CREDENTIALS` | Wrong username or password on `LOGIN`. | `{"id":"15","ok":false,"error":"INVALID_CREDENTIALS","message":"Invalid username or password."}` |
| `INVALID_TOKEN` | Missing, expired, or revoked session token on `RESUME`. | `{"id":"15b","ok":false,"error":"INVALID_TOKEN","message":"Your session expired, please log in again."}` |
| `ALREADY_LOGGED_IN` | Connection already logged in, or user already has an active session. | `{"id":"16","ok":false,"error":"ALREADY_LOGGED_IN","message":"User is already logged in."}` |
| `USER_EXISTS` | Username already taken on `REGISTER`. | `{"id":"17","ok":false,"error":"USER_EXISTS","message":"Username already exists."}` |
| `NOT_FOUND` | Target user or group does not exist. | `{"id":"18","ok":false,"error":"NOT_FOUND","message":"Recipient 'charlie' not found."}` |
| `NOT_A_MEMBER` | User attempted to send, view history, or leave a group they have not joined. | `{"id":"19","ok":false,"error":"NOT_A_MEMBER","message":"You are not a member of group 'team'."}` |
| `FORBIDDEN` | Authenticated user lacks permission for the requested action. | `{"id":"20","ok":false,"error":"FORBIDDEN","message":"Access denied."}` |
| `NOT_OWNER` | User tried to edit or delete a message they did not send. | `{"id":"20b","ok":false,"error":"NOT_OWNER","message":"You can only modify your own messages."}` |
| `GONE` | Target message has already been deleted. | `{"id":"20c","ok":false,"error":"GONE","message":"Message has been deleted."}` |
| `RATE_LIMITED` | Too many failed logins, registrations, messages, or connections; includes `retryAfterSeconds`. | `{"id":"21","ok":false,"error":"RATE_LIMITED","retryAfterSeconds":60,"message":"Too many failed login attempts. Try again in 60s."}` |
| `GROUP_EXISTS` | Group name already exists on `GROUP_CREATE` or `GROUP_UPDATE_INFO`. | `{"id":"22","ok":false,"error":"GROUP_EXISTS","message":"Group 'team' already exists."}` |
| `NOT_ADMIN` | Non-admin attempted an `ADMIN_OF_GROUP` action. | `{"id":"22b","ok":false,"error":"NOT_ADMIN","message":"Only group admins can perform this action"}` |
| `LAST_ADMIN` | Attempted to demote, remove, or leave as the last admin while other members remain. | `{"id":"22c","ok":false,"error":"LAST_ADMIN","message":"Cannot remove the last admin"}` |
| `INVALID_CODE` | Unknown or regenerated group invite code on `GROUP_JOIN_BY_CODE`. | `{"id":"22d","ok":false,"error":"INVALID_CODE","message":"Invalid invite code"}` |
| `PIN_LIMIT` | Group already has the maximum of 5 pinned messages. | `{"id":"22e","ok":false,"error":"PIN_LIMIT","message":"Group already has the maximum of 5 pinned messages"}` |
| `TOO_LONG` | Incoming line exceeded 64 KB UTF-8 limit (connection closed). | `{"ok":false,"error":"TOO_LONG","message":"Line exceeds maximum length of 65536 bytes."}` |
| `UNSUPPORTED_PROTOCOL` | Invalid first line, handshake timeout, or `protocol != 2` (connection closed). | `{"id":"1","ok":false,"error":"UNSUPPORTED_PROTOCOL","message":"Unsupported protocol version: 1"}` |
| `INTERNAL` | Unexpected server error. | `{"id":"23","ok":false,"error":"INTERNAL","message":"Internal server error."}` |

---

## Validation & Rate Limits (Defaults)

- **Username**: 3–30 characters from `[A-Za-z0-9_.-]`.
- **Password**: 8–72 characters, maximum 72 UTF-8 bytes.
- **Group name**: 3–50 characters from `[A-Za-z0-9_ .-]` (non-blank).
- **Message text**: 1–4000 characters after trimming, no control characters except `\n` and `\t`.
- **History limit**: integer `1..200`.
- **Client message id (`clientMsgId`)**: optional valid UUID string.
- **Rate limits**: 5 failed logins / 60s per address (or 10 / 60s per username) -> 60s lockout; 5 registrations / hour per address; 5 messages/sec (burst 10) per connection (50 rejections / 60s closes connection); 20 connections (5 unauthenticated) per address; 3 malformed pre-auth lines close connection.

---

## TLS Transport & Troubleshooting

Protocol v2 runs identically over plain TCP or TLS 1.3 / 1.2 (`SSLServerSocket` / `SSLSocket` with HTTPS endpoint identification).

- **Server config**: `server.tls.enabled` (`false`), `server.tls.required` (`false`), `server.tls.port` (`9443`), `server.tls.keystore` (PKCS12), `server.tls.keystorePassword`, `server.tls.protocols` (`TLSv1.3,TLSv1.2`).
- **Self-signed dev cert**: `scripts/generate-cert.bat` / `scripts/generate-cert.sh` creates `certs/server.p12` + `certs/server.crt` with SANs for `localhost`, `127.0.0.1`, and an optional extra host/IP.
- **Let's Encrypt / PEM conversion**: `openssl pkcs12 -export -in fullchain.pem -inkey privkey.pem -out certs/server.p12 -name chatserver`.
- **Client troubleshooting messages**:
  - `Certificate not trusted...`: Select the server's `.crt`/`.pem` in **Settings -> Trusted certificate**.
  - `Certificate does not match the host.`: Connect using a hostname/IP listed in the certificate's SANs (or re-run `generate-cert` with that host/IP).
  - `Server does not speak TLS...`: Client has **Use TLS** enabled on a plain TCP port.
  - `Connection closed before handshake...`: Server requires TLS while the client has **Use TLS** unchecked.
  - `Connection refused...`: Server is not listening on the configured host/port.


---

## Phase 2.3: File & Image Attachments

### `SEND_MESSAGE` with `attachmentId`
Clients upload files first via the dedicated HTTP(S) endpoint (`POST /files/upload`) to obtain an `attachmentId`, then send `SEND_MESSAGE` with optional `text` (caption) and `attachmentId`:
```json
{"id":"m1","type":"SEND_MESSAGE","conversation":"user:bob","text":"Check this out","clientMsgId":"uuid-1","replyTo":null,"attachmentId":"8e4d7a10-2a4c-4d21-9b81-223c1b0a1234"}
```
- Only the original uploader may attach their `attachmentId` (otherwise `FORBIDDEN`).
- An `attachmentId` can be attached to **at most one** message (re-use returns `FORBIDDEN`; unknown IDs return `NOT_FOUND`; deleted IDs return `GONE`).

### `MESSAGE` and `HISTORY` `attachment` object
Every message in `MESSAGE` events and `HISTORY` replies includes `"attachment"`: `null` when no attachment is present (or after soft-delete), or:
```json
{
  "id": "8e4d7a10-2a4c-4d21-9b81-223c1b0a1234",
  "name": "photo.png",
  "mime": "image/png",
  "size": 124580,
  "hasThumb": true
}
```
Stored filenames and filesystem paths are never exposed in protocol payloads. Replying to an attachment-only message quotes `"attachment"` as the preview label.

### Attachment Error Codes
- `FILE_TOO_LARGE` (HTTP `413`): Upload exceeds `file.maxBytes` (default 10 MB), enforced while streaming.
- `UNSUPPORTED_TYPE` (HTTP `415`): Magic-byte/content inspection failed or file extension mismatches detected content.
- `INVALID_FILE` (HTTP `400`): Corrupt image, image > 40 MP pixel limit, or invalid/zip-bomb DOCX archive.
- `EMPTY_FILE` (HTTP `400`): 0-byte upload rejected.
- `UNAUTHORIZED` (HTTP `401`): Missing, invalid, or expired Bearer session token.
- `FORBIDDEN` (HTTP `403`): Accessing or attaching a file you are not authorized to access.
- `NOT_FOUND` (HTTP `404`): Unknown attachment ID or thumbnail requested for non-image.
- `GONE` (HTTP `410`): Message or attachment has been soft-deleted.

---

## Phase 2.4: People, Search, Conversation Settings & Account Security

### Blocking (`BLOCK_USER`, `UNBLOCK_USER`, `BLOCKED_LIST`)
```json
{"id":"b1","type":"BLOCK_USER","user":"bob"}
{"id":"b2","type":"UNBLOCK_USER","user":"bob"}
{"id":"b3","type":"BLOCKED_LIST"}
```
- `BLOCK_USER` and `UNBLOCK_USER` are idempotent; blocking yourself returns `BAD_REQUEST`.
- **Symmetric send rule**: if A has blocked B, neither B nor A can send direct `SEND_MESSAGE` or `TYPING` to the other (`CommandRouter` rejects with `BLOCKED`; nothing is stored or delivered). Existing shared group chats continue working normally for group messages.
- **Presence & Last Seen**: `USERS`, `ALL_USERS`, `STATUS` events, `GET_PROFILE`, `RECEIPT`, and `REACTION` events suppress online status, `lastSeenAt`, and direct-chat events when either side has blocked the other.
- `GroupService` rejects `GROUP_ADD_MEMBER` with `BLOCKED` if either user blocks the other.

### User & Message Search (`SEARCH_USERS`, `SEARCH_MESSAGES`)
- `SEARCH_USERS {"id":"su","type":"SEARCH_USERS","query":"bo","limit":20}`: case-insensitive prefix/substring match on `username` and `display_name` with LIKE wildcards escaped, min query length 2, limit 1..20. Excludes caller, users who blocked caller, and non-active users.
- `SEARCH_MESSAGES {"id":"sm","type":"SEARCH_MESSAGES","conversation":"group:team","query":"alpha","from":"2026-01-01","to":"2026-12-31","limit":50,"before":100}`: `conversation` is optional (omit for global search across caller's own conversations only). Membership is enforced in the SQL join; soft-deleted messages and `SYSTEM` messages never match; attachment messages match on caption and original filename. Uses MySQL `FULLTEXT` (`IN BOOLEAN MODE` with operators stripped) or `LIKE` fallback on SQLite. Query text and snippets are never logged.

### Conversation Settings (`SET_CONVERSATION_SETTINGS`, `CONVERSATION_SETTINGS_LIST`)
```json
{"id":"cs1","type":"SET_CONVERSATION_SETTINGS","conversation":"user:bob","muted":true,"archived":true}
{"id":"cs2","type":"CONVERSATION_SETTINGS_LIST"}
```
- `conversation_settings` is the single source of truth for per-user `muted` and `archived` flags (synced with `group_members.muted` for groups). Syncs across connections via `{"event":"CONVERSATION_SETTINGS","conversation":"...","muted":bool,"archived":bool}`.

### Account Security, Profile & Preferences
- `CHANGE_PASSWORD {"id":"cp","type":"CHANGE_PASSWORD","oldPassword":"...","newPassword":"..."}`: verifies old password with BCrypt (wrong password returns `WRONG_PASSWORD` and triggers the login lockout limiter; weak new password returns `WEAK_PASSWORD`), keeps the **current** session active, revokes all other tokens, and disconnects other live connections with `{"event":"SESSION_REVOKED","reason":"Password changed"}`.
- `LOGOUT_OTHER_SESSIONS` / `SESSIONS_LIST`: revokes all tokens except the current one or lists session timestamps/labels (never token values).
- `GET_PROFILE {"user":"..."}` / `UPDATE_PROFILE {"displayName":"...","bio":"...","avatarAttachmentId":"..."}`
- `GET_PREFERENCES` / `SET_PREFERENCES {"soundEnabled":bool,"desktopNotifications":bool,"notifyMentionsOrDms":bool,"sendReadReceipts":bool,"unarchiveOnMessage":bool}`
