# Real-Time Chat Application

A multi-client TCP chat server in pure Java (`ServerSocket` / `Socket`) paired with a JavaFX 21 desktop client and MySQL 8 persistence.

## Features
- **Authentication:** User registration and login with BCrypt password hashing (`jBCrypt`), plus duplicate concurrent login rejection.
- **One-on-One & Rich Messaging:** Real-time direct messages, offline message storage & delivery on next login, chronological conversation history (`HISTORY`), message replies, edits, soft deletes, delivery/read receipts, typing indicators, emoji reactions, and HTTP(S) file & image attachments with thumbnails.
- **Groups:** Create, join (by name or `SecureRandom` invite code), leave, roles (`ADMIN`/`MEMBER`), member management, pinned messages (up to 5), per-user mute, group name/description updates, live group updates (`GROUP_UPDATE`), and join-time-filtered group history (`sent_at >= joined_at`).
- **Presence & Unread Badges:** Live `ONLINE` / `OFFLINE` status updates, `lastSeenAt` tracking, online users list, unread message counters, and sidebar last-message previews.
- **Resilient Desktop UI:** Dark and light CSS themes switchable at runtime, unfocused sound + taskbar attention notifications, and automatic exponential-backoff reconnect (`2s`–`30s`) with silent `RESUME` token re-login.
- **People, Search & Settings (Phase 2.4):** User blocking/unblocking (symmetric DM & presence/last-seen/typing/receipt/reaction suppression), debounced server user search, in-chat message search with date filters (plus server-side global search), per-conversation mute & archive, profile editing, notification preferences, password change (revoking other sessions), and logout other sessions.

## Screenshots
Save screenshots to `docs/screenshots/` using the filenames below:

- **Login & Register:** `docs/screenshots/login.png`
- **Main Chat (Dark Theme):** `docs/screenshots/main-dark.png`
- **Main Chat (Light Theme):** `docs/screenshots/main-light.png`
- **Group Chat & Dialogs:** `docs/screenshots/groups.png`

---

## Architecture Overview

### Server Layers (`src/main/java/com/surya/chat/`)
- **Network (`ChatServer`, `ChatConnection`, `TcpChatConnection`, `ClientHandler`, `CommandRouter`, `RateLimiter`, `ConnectionLimiter`, `SessionRegistry`):** `ServerSocket`/`SSLServerSocket` accept loop on the main thread with per-IP connection limits; `TcpChatConnection` wraps each socket with a bounded outgoing queue and writer thread; `ClientHandler` enforces 10s `HELLO` handshake and 60s idle timeouts (`IDLE_TIMEOUT`); `CommandRouter` enforces central authorization policies, rate limits, and `RESUME` token sessions before dispatching to services.
- **Protocol (`Commands`, `ErrorCodes`, `JsonCodec`, `ProtocolParser`, `Validator`):** UTF-8 newline-delimited JSON (Protocol v2) powered by Jackson, with a 64 KB max line limit (`TOO_LONG`), strict field-type/range validation, and `PING` heartbeats.
- **Service (`AuthService`, `MessageService`, `GroupService`, `PresenceService`):** Business rules, membership checks, idempotent message storage (`clientMsgId`), store-first-then-deliver persistence, and presence broadcasts.
- **Data (`Database`, `UserDao`, `MessageDao`, `GroupDao`):** Flyway database migrations (`src/main/resources/db/migration/`), HikariCP connection pool, and parameterized JDBC (`PreparedStatement`) queries against MySQL 8 (with SQLite support for automated tests).

### Client Layers (`chat-client/src/main/java/com/surya/chat/client/`)
- **Network (`ClientConnection`, `ServerMessage`, `ServerMessageParser`, `RequestTracker`):** Pure TCP socket + single daemon reader thread (`chat-client-reader`) with `synchronized send(String)`, `ConcurrentHashMap`-backed `RequestTracker` with request-id correlation and timeouts, and zero JavaFX dependencies.
- **Service (`AuthService`, `ChatService`, `ReconnectBackoff`):** Off-FX-thread sending/reconnecting (`HELLO` -> `RESUME` -> `USERS`/`ALL_USERS`/`GROUPS` -> reload open history) using an in-memory session token (no password stored in memory), UUID `clientMsgId` generation on `SEND_MESSAGE`, and exponential backoff (`2s, 4s, 8s, 16s, 30s`).
- **Model (`SessionState`, `Conversation`, `ChatMessage`):** Observable lists/properties bound directly to JavaFX controls.
- **UI (`ChatApp`, `LoginController`, `MainController`, `ConversationCell`, `MessageCell`, `NewGroupDialog`, `SettingsDialog`):** FXML layouts styled via CSS variables (`theme-dark.css`, `theme-light.css`, `components.css`).

### Threading Model
- **Server:** One main accept thread + cached worker thread pool (one thread per client socket); `finally` cleanup removes the session and broadcasts `OFFLINE`.
- **Client:** The JavaFX Application Thread only renders UI and handles events (never blocks on socket I/O). All socket reads run on `ClientConnection`'s daemon reader thread, writes/connects run on background executors, and every UI mutation is marshaled via `Platform.runLater(...)`.

### Protocol Summary
Line-based UTF-8 JSON TCP protocol (**Protocol v2**; max 64 KB per line). Every connection starts with a `HELLO` handshake (`{"id":"1","type":"HELLO","protocol":2,"client":"javafx"}`). See [docs/protocol-v2.md](docs/protocol-v2.md) for the full specification.

| Direction | Command / Event | JSON Shape |
| --- | --- | --- |
| Client → Server | Handshake | `{"id":"1","type":"HELLO","protocol":2,"client":"javafx"}` |
| Client → Server | Register / Login | `{"id":"...","type":"REGISTER"\|"LOGIN","username":"...","password":"..."}` |
| Client → Server | Send / Edit / Delete | `{"id":"...","type":"SEND_MESSAGE","conversation":"user:bob"\|"group:team","text":"...","clientMsgId":"...","replyTo":41}`, `EDIT_MESSAGE`, `DELETE_MESSAGE` |
| Client → Server | Groups | `{"id":"...","type":"GROUP_CREATE"\|"GROUP_JOIN"\|"GROUP_LEAVE","name":"..."}`, `{"id":"...","type":"GROUPS"}` |
| Client → Server | History / Users / Logout | `{"id":"...","type":"HISTORY","conversation":"...","limit":50}`, `USERS`, `ALL_USERS`, `LOGOUT` |
| Server → Client | Replies | `{"id":"...","ok":true,...}` or `{"id":"...","ok":false,"error":"CODE","message":"..."}` |
| Server → Client | Live Events | `{"event":"MESSAGE","messageId":1,"conversation":"...","from":"...","text":"...","sentAt":"..."}`, `{"event":"STATUS","user":"...","online":true\|false}` |

---

## Setup

### Prerequisites
- **Java:** JDK 17+
- **Maven:** 3.8+ (or IntelliJ IDEA bundled Maven)
- **Database:** MySQL 8.0.16+

### 1. Database & Configuration
1. Load the schema into MySQL:
   ```bash
   mysql -u root -p < sql/schema.sql
   ```
2. Copy the example config and add your MySQL credentials:
   ```bash
   cp src/main/resources/config.properties.example src/main/resources/config.properties
   ```
   Edit `src/main/resources/config.properties` (`db.url`, `db.user`, `db.password`).

### 2. Optional TLS Transport
For local development, `server.tls.enabled=false` by default (plain TCP on port `9090`, file HTTP on port `9091`) and the client's **Use TLS** switch defaults to off for `localhost` / `127.0.0.1`. To enable TLS:
1. Generate a development PKCS12 keystore and public `.crt` with `localhost` and `127.0.0.1` SANs (pass an optional LAN IP or hostname as the first argument):
   ```bat
   scripts\generate-cert.bat
   ```
   ```bash
   ./scripts/generate-cert.sh
   ```
2. Enable TLS in `src/main/resources/config.properties`:
   ```properties
   server.tls.enabled=true
   server.tls.required=false
   server.tls.port=9443
   server.tls.keystore=certs/server.p12
   server.tls.keystorePassword=changeit
   server.tls.protocols=TLSv1.3,TLSv1.2
   ```
   Set `server.tls.required=true` to disable the plain TCP listener on `server.port`.
3. For a real CA certificate (e.g. Let's Encrypt), convert `fullchain.pem` and `privkey.pem` to PKCS12:
   ```bash
   openssl pkcs12 -export -in fullchain.pem -inkey privkey.pem -out certs/server.p12 -name chatserver
   ```
4. In the desktop client **Settings**, set the TLS port (`9443`), check **Use TLS**, select `certs/server.crt` under **Trusted certificate** (for self-signed certs), and click **Test connection**.

### 2. Run Server & Client

> **Recommended (run the built shaded JARs directly):**
> ```powershell
> # Start server (from project root)
> java -jar target/chat-app-1.0.0-SNAPSHOT.jar
>
> # Start desktop client (from project root)
> java -jar chat-client/target/chat-client-1.0.0-SNAPSHOT.jar
> ```
> *(If you modified server or client code, rebuild the JARs first with `mvn clean package` in root and in `chat-client/`.)*

Or using the root launcher scripts (builds shaded JARs automatically if missing):
```bat
run-server.bat
run-client.bat
```
Or via Maven directly:
```bash
# Server (from project root)
mvn exec:java

# Client (from chat-client/)
cd chat-client
mvn javafx:run
```

### 3. Run Tests
```bash
# Server tests (43 tests)
mvn test

# Client tests (40 tests)
cd chat-client
mvn test
```

---

## Packaging & Optional Windows Installer

### Runnable Fat JARs
```bash
mvn clean package
mvn -f chat-client/pom.xml clean package
```
Outputs:
- `target/chat-app-1.0.0-SNAPSHOT.jar` (`com.surya.chat.ChatServer`)
- `chat-client/target/chat-client-1.0.0-SNAPSHOT.jar` (`com.surya.chat.client.Launcher`, bundling OpenJFX 21 for Windows)

### Optional `jpackage` Windows Installer
Prerequisites: JDK 17+ (`jpackage`) and **WiX Toolset 3.x** on `PATH` (required by `jpackage` on Windows to build `.msi`/`.exe` installers).
```bash
jpackage ^
  --type exe ^
  --name "RealTimeChat" ^
  --input chat-client/target ^
  --main-jar chat-client-1.0.0-SNAPSHOT.jar ^
  --main-class com.surya.chat.client.Launcher ^
  --win-shortcut ^
  --win-menu
```

---

## Design Decisions & Known Limitations
- **Raw TCP sockets instead of Spring/WebSockets:** Exposes framing, `synchronized` socket writes, thread lifecycles, and connection cleanup explicitly.
- **Line-based `|` protocol:** Easy to inspect and test with `telnet`/`ncat`; message text escapes `\` and `\n` and uses field-limited splitting so `|` inside messages is preserved.
- **BCrypt + `PreparedStatement`:** Passwords are never stored in plaintext, and all SQL queries are parameterized.
- **Group history visibility (`sent_at >= joined_at`):** Joining or rejoining a group only exposes messages sent after the user's latest `joined_at` timestamp.
- **In-memory session tokens for reconnect:** After login/register, the client stores only the session token in memory (never on disk or in `Preferences`) and clears the password field immediately; reconnects use `HELLO -> RESUME` without resending passwords.
- **Known limitations:** Group `SYSTEM` audit messages (G8) were skipped to keep `messages` schema and receipt/reaction queries non-invasive; offline group messages are fetched via `HISTORY` on open rather than pushed on login; group timestamps use MySQL `TIMESTAMP` (1-second precision); SQLite test mode uses a `LIKE` fallback for `SEARCH_MESSAGES` while MySQL uses the `FULLTEXT` index; the client UI provides in-chat message search (global search is server-protocol only) and text profile editing (avatar attachment upload is supported in the server protocol without a Settings avatar file picker).

## Attribution
- Emoji reaction icons (`chat-client/src/main/resources/com/surya/chat/client/emoji/`) are from [Twemoji](https://github.com/twitter/twemoji) (graphics licensed under CC-BY 4.0).

## What I Learned
<!-- Fill in your own reflections here -->
- ...
