# Real-Time Chat Application V1 & V2

A desktop messaging platform built from scratch in pure Java: a multi-client TCP/TLS server, a JavaFX 21 client, a dedicated HTTP(S) file-transfer endpoint, and MySQL 8 persistence. It uses a custom JSON-line protocol (**Protocol v2**) with no Spring and no WebSocket framework.

**Author:** Surya Shekhar Bose
**Status:** Phases 2.0 to 2.4 complete. Phase 2.5 (deployment and web client) is a [known gap](#known-gaps)....

## Screenshots

| Main chat (dark) | Main chat (light) |
|---|---|
| ![Main dark](docs/screenshots/main-dark.png) | ![Main light](docs/screenshots/main-light.png) |

| Group info (dark) | Group info (light) |
|---|---|
| ![Group info dark](docs/screenshots/group-info-dark.png) | ![Group info light](docs/screenshots/group-info-light.png) |

| Search and block (dark) | Search and block (light) |
|---|---|
| ![Phase 2.4 dark](docs/screenshots/phase24-dark.png) | ![Phase 2.4 light](docs/screenshots/phase24-light.png) |

## Features

**Accounts and sessions**
- Register and login with BCrypt (`jBCrypt`), duplicate-login protection
- 256-bit `SecureRandom` session tokens (only SHA-256 hashes stored), `RESUME` reconnects
- Change password (revokes other sessions), list sessions, log out other sessions

**Messaging**
- Real-time one-on-one chat, offline storage and delivery, chronological history
- Replies with quoted preview and jump-to-message, edit, soft delete
- Sent, delivered and read receipts (with a privacy toggle), typing indicators, emoji reactions
- Idempotent sends: a retry with the same `clientMsgId` never creates a duplicate

**Groups**
- Create and join by name or invite code, `ADMIN` and `MEMBER` roles, member management
- Pinned messages (up to 5), per-user mute, name and description updates with live `GROUP_UPDATE` events
- History is filtered to messages sent after the member joined

**Files and images** (separate HTTP(S) path, never the chat socket)
- Streamed 10 MB size limit, magic-byte validation for JPG, JPEG, PNG, PDF, DOCX and TXT
- Image re-encoding with a 40 MP decompression-bomb guard, 320 px thumbnails
- Path-traversal protection, random stored names, member-only downloads, orphan cleanup

**People, search and settings**
- Symmetric block and unblock (suppresses messages, presence, last seen, typing, receipts, reactions)
- User search, in-chat message search with date filter, per-conversation mute and archive
- Profile editing and notification preferences

**Security**
- TLS 1.3 and 1.2, one central authorization policy table for every command
- Rate limits on auth, messaging, receipts, search, blocking, invites and uploads, plus per-address connection caps
- Parameterized queries only, input validation, logs contain events and never message text

**Desktop UI**
- Dark and light themes, sound and taskbar notifications when unfocused
- Automatic reconnect with exponential backoff (2 s to 30 s)

## Quick Start

### Prerequisites
- JDK 17+
- Maven 3.8+
- MySQL 8.0.16+

### 1. Database and configuration
Flyway runs migrations `V1` to `V9` automatically on startup.
```bash
mysql -u root -p -e "CREATE DATABASE IF NOT EXISTS chat_app;"
cp src/main/resources/config.properties.example src/main/resources/config.properties
```
Edit `config.properties` and set `db.url`, `db.user` and `db.password`. This file is not committed.

### 2. Build
```bash
mvn clean package                              # server + tests
cd chat-client && mvn clean package            # client + tests
```

### 3. Run
```bash
java -jar target/chat-app-1.0.0-SNAPSHOT.jar                      # server
java -jar chat-client/target/chat-client-1.0.0-SNAPSHOT.jar       # client
```
Alternatives: `run-server.bat` and `run-client.bat`, or `mvn exec:java` (server) and `cd chat-client && mvn javafx:run` (client).

By default the server runs in plain mode (chat on port `9090`, files on `9091`) and the client's **Use TLS** switch is off for `localhost`.

### 4. Enable TLS (optional for local use)
1. Generate a development keystore and certificate (add a LAN IP or hostname as the first argument if needed):
   ```bash
   ./scripts/generate-cert.sh        # Windows: scripts\generate-cert.bat
   ```
2. In `config.properties`:
   ```properties
   server.tls.enabled=true
   server.tls.required=false
   server.tls.port=9443
   server.tls.keystore=certs/server.p12
   server.tls.keystorePassword=changeit
   server.tls.protocols=TLSv1.3,TLSv1.2
   ```
   Set `server.tls.required=true` to disable the plain listener.
3. In the client's **Settings**: set the TLS port to `9443`, tick **Use TLS**, choose `certs/server.crt` as the trusted certificate, then click **Test connection**.

For a real CA certificate (for example Let's Encrypt), convert it to PKCS12:
```bash
openssl pkcs12 -export -in fullchain.pem -inkey privkey.pem -out certs/server.p12 -name chatserver
```

## Demo Flow

1. Start the server and open two clients. Register `alice` and `bob`.
2. Send messages both ways and watch sent, delivered and read states change.
3. Reply to, edit, delete and react to a message.
4. Create a group, add the second user and pin a message.
5. Send an image and a PDF. Rename an `.exe` to `.png` and confirm it is rejected.
6. Block a user and confirm their messages return `BLOCKED`.
7. Change the password and confirm the other window logs out.
8. Restart the server and confirm history persists.

## Protocol

UTF-8 JSON lines, 64 KB maximum line length, a request id on every command. Server events carry no id. Every connection starts with `HELLO`, which checks the protocol version, followed by `REGISTER`, `LOGIN` or `RESUME`.

```json
{"id":"1","type":"HELLO","protocol":2,"client":"javafx"}
```

- Every command, event and error code: [docs/protocol-v2.md](docs/protocol-v2.md)
- File upload and download flow (`POST /files/upload`, `GET /files/{id}`, `GET /files/{id}/thumb`): [docs/file-transfer.md](docs/file-transfer.md)

## Architecture

```
Transport (TCP / TLS)  ->  ChatConnection interface
          |
   CommandRouter        session check, rate limit, authorization, block check
          |
   Services             Auth, Session, Message, Group, Presence, Typing,
          |             Attachment, FileValidation, Block, Account
   DAOs / Database      HikariCP, PreparedStatement only
```

- **Server** (`src/main/java/com/surya/chat/`): `ChatServer` runs the plain and TLS accept loops and the file server. `TcpChatConnection` gives each connection a bounded outgoing queue and writer thread so a slow client cannot block others. `CommandRouter` enforces a central policy table (`PUBLIC_AFTER_HELLO`, `AUTHENTICATED`, `MEMBER_OF_CONVERSATION`, `ADMIN_OF_GROUP`).
- **Client** (`chat-client/`): `ClientConnection` has no JavaFX dependency. `RequestTracker` matches replies to request ids. `ChatService` handles heartbeat, backoff, `RESUME`, receipt batching and typing throttles.
- **Threading:** the JavaFX thread only renders. Socket, reconnect and file work run on background threads and update the UI through `Platform.runLater`. The server runs one worker per client plus a bounded pool for file transfers and a scheduler for expired sessions and orphan attachments.
- **Migrations** (`src/main/resources/db/migration/`): `V1__baseline.sql` to `V9__backfill_delivered_status.sql`.

## Project Structure

```
RealTime Chat Application/
├── pom.xml                         # Server Maven build (Java 17, shaded JAR)
├── README.md
├── run-server.bat, run-client.bat
├── realtime-chat.code-workspace    # Multi-folder IDE workspace (server + client)
├── chat_app_before_2_1.sql         # Pre-2.1 MySQL backup (used for migration checks)
│
├── docs/
│   ├── protocol-v2.md              # Current protocol reference
│   ├── protocol.md                 # Original v1 protocol
│   ├── file-transfer.md
│   ├── load-test-results.md
│   ├── prd-conformance.md
│   └── screenshots/
│
├── scripts/                        # generate-cert.bat / generate-cert.sh
├── sql/schema.sql
│
├── src/                            # Backend server
│   ├── main/java/com/surya/chat/
│   │   ├── ChatServer.java
│   │   ├── dao/                    # Attachment, Block, ConversationSettings, Group,
│   │   │                           # Message, MessageStatus, Reaction, Session, User
│   │   ├── db/                     # Database (HikariCP + Flyway)
│   │   ├── model/                  # Attachment, Group, Message, User
│   │   ├── network/                # ChatConnection, TcpChatConnection, ClientHandler,
│   │   │                           # CommandRouter, SessionRegistry, FileHttpServer,
│   │   │                           # RateLimiter, ConnectionLimiter
│   │   ├── protocol/               # Commands, ErrorCodes, JsonCodec, ProtocolParser,
│   │   │                           # ProtocolException, Validator
│   │   ├── service/                # Account, Attachment, Auth, Block, FileValidation,
│   │   │                           # Group, Message, Presence, Session, Typing
│   │   └── util/                   # Config, PasswordUtil
│   ├── main/resources/
│   │   ├── config.properties.example
│   │   ├── logging.properties
│   │   └── db/migration/           # V1 to V9
│   └── test/java/com/surya/chat/   # Integration tests per phase, plus dao/, db/,
│                                   # network/, protocol/ and service/ unit tests
│
└── chat-client/                    # JavaFX 21 desktop client
    ├── pom.xml
    ├── README.md
    └── src/
        ├── main/java/com/surya/chat/client/
        │   ├── ChatApp.java, Launcher.java
        │   ├── model/              # ChatMessage, Conversation, SessionState
        │   ├── net/                # ClientConnection, RequestTracker, ServerMessage,
        │   │                       # ServerMessageParser, SslContextFactory
        │   ├── service/            # AuthService, ChatService, FileTransferService,
        │   │                       # ReconnectBackoff
        │   ├── ui/                 # Login/Main controllers, ConversationCell, MessageCell,
        │   │                       # GroupInfoDialog, NewGroupDialog, SettingsDialog
        │   └── util/               # AvatarFactory, EmojiAssets, NotificationHelper,
        │                           # Prefs, TimeFormat
        ├── main/resources/com/surya/chat/client/
        │   ├── css/                # theme-dark, theme-light, components
        │   ├── emoji/              # Twemoji PNGs
        │   └── fxml/               # login.fxml, main.fxml
        └── test/java/com/surya/chat/client/   # net/, service/, ui/ and util/ tests
```

### Tech stack
| Layer | Technology |
|---|---|
| Language | Java 17 |
| Client | JavaFX 21, FXML, CSS themes |
| Networking | `ServerSocket` / `SSLServerSocket`, `HttpServer` / `HttpsServer` |
| JSON | Jackson 2.19.1 |
| Database | MySQL 8 (SQLite for tests), HikariCP 5.1.0, Flyway 11.20.0 |
| Security | jBCrypt 0.4, `SecureRandom` tokens, TLS 1.3 and 1.2 |
| Build and test | Maven 3, JUnit 5 |

## Testing

```bash
mvn clean package                       # server tests
cd chat-client && mvn clean package     # client tests
```

| Suite | Tests |
|---|---|
| Server | 48 <!-- TODO: your earlier README said 45; confirm the current count --> |
| Client | 41 |

Coverage includes JSON parsing and validation, authorization rules, rate limiting, idempotent sends, receipt transitions, a v1 to v2 migration check, restart persistence, security cases (unauthorized access, forged ids, oversized messages, bad file types, login floods), and a 100-client load test that finished with no duplicate or lost messages.

- Load test details: [docs/load-test-results.md](docs/load-test-results.md)
- Requirement-by-requirement check against the PRD: [docs/prd-conformance.md](docs/prd-conformance.md)

## Known Gaps

**Phase 2.5 is not built.** The PRD allows Phases 2.4 and 2.5 to be listed as known gaps.

- VPS deployment as a service
- Nightly database backup
- WebSocket gateway
- Mobile-first web client
- Domain name and HTTPS for the web client

**Current limitations**
- No group `SYSTEM` audit messages ("alice added bob")
- Global message search and the avatar picker work on the server but are not exposed in the desktop UI, which offers in-chat search and text profile editing
- Offline group messages are fetched through `HISTORY` when a group is opened, not pushed at login
- Group `joined_at` comparisons use 1-second `TIMESTAMP` precision

## Roadmap
- Global search bar and avatar picker in the desktop UI
- End-to-end encryption with per-device key exchange
- Multi-device sync and native push notifications
- `Dockerfile` and `docker-compose.yml` (app, MySQL 8, certificate volume)

## What I Learned

<!-- TODO: edit these into your own words. -->

- **Give messages a stable identity early.** Replies, edits, deletes, reactions and receipts all depend on message ids, and a client-generated id makes retries safe.
- **Version the protocol and the schema.** Request ids removed the ambiguity of v1, and versioned migrations let existing data survive the upgrade.
- **Centralize authorization.** One policy table that every command passes through is easier to test and harder to forget than checks scattered across handlers.
- **Test concurrency for real.** The 100-client load test showed thread behavior that unit tests never did.
- **Security is many small habits.** Prepared statements, content-based file checks, random stored names, rate limits and no message text in logs each close a different hole.
- **Build in shippable phases.** Ending each phase with something runnable and committed kept the scope under control.

## Attribution

Emoji reaction icons are from [Twemoji](https://github.com/twitter/twemoji), graphics licensed under CC-BY 4.0.
