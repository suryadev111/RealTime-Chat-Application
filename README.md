# Real-Time Chat Application

A multi-client TCP chat server in pure Java (`ServerSocket` / `Socket`) paired with a JavaFX 21 desktop client and MySQL 8 persistence.

## Features
- **Authentication:** User registration and login with BCrypt password hashing (`jBCrypt`), plus duplicate concurrent login rejection.
- **One-on-One Messaging:** Real-time direct messages, offline message storage & delivery on next login, and chronological conversation history (`HISTORY`).
- **Groups:** Create, join, and leave groups; live group messaging with sender labels; and join-time-filtered group history (`sent_at >= joined_at`).
- **Presence & Unread Badges:** Live `ONLINE` / `OFFLINE` status updates, online users list, unread message counters, and sidebar last-message previews.
- **Resilient Desktop UI:** Dark and light CSS themes switchable at runtime, unfocused sound + taskbar attention notifications, and automatic exponential-backoff reconnect (`2s`–`30s`) with silent re-login.

## Screenshots
Save screenshots to `docs/screenshots/` using the filenames below:

- **Login & Register:** `docs/screenshots/login.png`
- **Main Chat (Dark Theme):** `docs/screenshots/main-dark.png`
- **Main Chat (Light Theme):** `docs/screenshots/main-light.png`
- **Group Chat & Dialogs:** `docs/screenshots/groups.png`

---

## Architecture Overview

### Server Layers (`src/main/java/com/surya/chat/`)
- **Network (`ChatServer`, `ClientHandler`, `SessionRegistry`):** `ServerSocket` accept loop on the main thread; one `ClientHandler` per TCP socket on a cached thread pool; `ConcurrentHashMap` in `SessionRegistry` for atomic login/logout state; `synchronized send()` per socket.
- **Service (`AuthService`, `MessageService`, `GroupService`, `PresenceService`):** Business rules, membership checks, store-first-then-deliver persistence, and presence broadcasts.
- **Data (`Database`, `UserDao`, `MessageDao`, `GroupDao`):** HikariCP connection pool and parameterized JDBC (`PreparedStatement`) queries against MySQL 8 (with SQLite support for automated tests).

### Client Layers (`chat-client/src/main/java/com/surya/chat/client/`)
- **Network (`ClientConnection`, `ServerMessage`, `ServerMessageParser`):** Pure TCP socket + single daemon reader thread (`chat-client-reader`) with `synchronized send(String)` and zero JavaFX dependencies.
- **Service (`AuthService`, `ChatService`, `ReconnectBackoff`):** Off-FX-thread sending/reconnecting, pending-request queue for matching `OK`/`ERROR`/`HISTORY` replies, and exponential backoff (`2s, 4s, 8s, 16s, 30s`).
- **Model (`SessionState`, `Conversation`, `ChatMessage`):** Observable lists/properties bound directly to JavaFX controls.
- **UI (`ChatApp`, `LoginController`, `MainController`, `ConversationCell`, `MessageCell`, `NewGroupDialog`, `SettingsDialog`):** FXML layouts styled via CSS variables (`theme-dark.css`, `theme-light.css`, `components.css`).

### Threading Model
- **Server:** One main accept thread + cached worker thread pool (one thread per client socket); `finally` cleanup removes the session and broadcasts `OFFLINE`.
- **Client:** The JavaFX Application Thread only renders UI and handles events (never blocks on socket I/O). All socket reads run on `ClientConnection`'s daemon reader thread, writes/connects run on background executors, and every UI mutation is marshaled via `Platform.runLater(...)`.

### Protocol Summary
Line-based UTF-8 TCP protocol (`|`-delimited; `\\` and `\n` escaped in message text). See [docs/protocol.md](docs/protocol.md) for the full specification.

| Direction | Command / Response | Format |
| --- | --- | --- |
| Client → Server | Register / Login | `REGISTER\|user\|pass`, `LOGIN\|user\|pass` |
| Client → Server | Direct / Group Message | `MSG\|toUser\|text`, `GROUP_MSG\|name\|text` |
| Client → Server | Groups | `GROUP_CREATE\|name`, `GROUP_JOIN\|name`, `GROUP_LEAVE\|name`, `GROUPS` |
| Client → Server | History / Users / Logout | `HISTORY\|withUserOrGroup\|limit`, `USERS`, `LOGOUT` |
| Server → Client | Replies | `OK\|message`, `ERROR\|reason` |
| Server → Client | Live Events | `MSG\|from\|text\|timestamp`, `GROUP_MSG\|group\|from\|text\|timestamp`, `STATUS\|user\|ONLINE\|OFFLINE` |
| Server → Client | Lists & History | `USERS\|u1,u2`, `GROUPS\|g1,g2`, `HISTORY\|sender\|text\|timestamp` |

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

### 2. Run Server & Client
Using the root launcher scripts (builds shaded JARs automatically if missing):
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
# Server tests (10 tests)
mvn test

# Client tests (16 tests)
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
- **In-memory credentials for reconnect:** The client keeps the password in memory only during an active session (never persisted to disk) to enable silent re-login after network drops.
- **Known limitations:** No TLS encryption (`SSLServerSocket` is future work); no typing indicators, read receipts, or file transfer; offline group messages are fetched via `HISTORY` on open rather than pushed on login; group timestamps use MySQL `TIMESTAMP` (1-second precision).

## What I Learned
<!-- Fill in your own reflections here -->
- ...
