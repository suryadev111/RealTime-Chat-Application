# File & Image Transfer Architecture (Phase 2.3)

## 1. Dedicated HTTP(S) Endpoint
File transfers are served by `FileHttpServer` (JDK `HttpServer` / `HttpsServer`) on its own port (`file.http.port`, default `9091`) and bounded worker pool (`file.http.threads`, default `8`) so large transfers never block the chat TCP socket.

- When `server.tls.enabled=true`, `FileHttpServer` automatically serves **HTTPS only** using the exact same `server.tls.keystore`, `server.tls.keystorePassword`, and `server.tls.protocols` settings as the chat TLS socket.
- Every endpoint requires `Authorization: Bearer <sessionToken>` validated against `SessionService.validateToken(token)` (constant-time SHA-256 hash comparison + expiry check). Tokens are never passed in URLs and never logged. Missing/invalid tokens return `401 UNAUTHORIZED`.

### Endpoints
- `POST /files/upload`
  - Streams the request body directly to a temporary file inside `file.storage.dir` (never buffered in memory).
  - Optional `X-Filename` header (URL-encoded) provides display metadata only; it is sanitized (path components, control characters, and leading dots stripped; max 120 chars) and **never** used for disk paths.
  - Returns `201 Created`:
    ```json
    {"ok":true,"attachment":{"id":"<uuid>","name":"photo.png","mime":"image/png","size":124580,"hasThumb":true}}
    ```
- `GET /files/{id}` & `GET /files/{id}/thumb`
  - Streams the stored file or 320px image thumbnail.
  - Response headers: `Content-Type: <detected-mime>`, `X-Content-Type-Options: nosniff`, `Content-Disposition: attachment; filename*=UTF-8''...` (`inline` only for `/files/{id}/thumb` on re-encoded PNG/JPEG).

## 2. Content Validation & Limits
Type detection relies strictly on **file content**, not client `Content-Type` or filename extension:
- **JPEG** (`FF D8 FF`), **PNG** (`89 50 4E 47 0D 0A 1A 0A`): checked against a `40 MP` pixel limit (`40,000,000` pixels), decoded and **re-encoded** via `ImageIO` to strip metadata and break polyglot files, plus a `320px` max thumbnail generated and stored under a separate random name.
- **PDF** (`%PDF-` header).
- **DOCX** (`PK\x03\x04` ZIP archive containing `[Content_Types].xml` and at least one `word/` entry, capped at `2,000` entries and `50 MB` uncompressed size to prevent zip bombs).
- **TXT**: valid UTF-8 with no NUL (`0x00`) bytes.
- **Extension mismatch**: if a known extension is provided and conflicts with the detected content (e.g., a PDF or `.exe` renamed to `.png`), the upload is rejected with `415 UNSUPPORTED_TYPE`.
- **Size limit**: `file.maxBytes` (default `10485760` / 10 MB) is checked on `Content-Length` and counted byte-by-byte while streaming; exceeding the limit immediately aborts the transfer and deletes the partial temp file (`413 FILE_TOO_LARGE`). Zero-byte files are rejected (`400 EMPTY_FILE`).

## 3. Storage Layout, Authorization & Cleanup
- Stored files live in `file.storage.dir` (default `data/attachments`, outside `src/` and `target/`) under `SecureRandom` 48-char hex names. Every path resolution is verified with `resolveInsideStorage(...)` to prevent path traversal (`../`, `%2e%2e`, backslashes).
- **Access control**:
  - Unattached uploads: accessible only by the uploader.
  - Direct messages: accessible only by sender and recipient.
  - Group messages: accessible only by **current** members of the group (removed members immediately receive `403 FORBIDDEN`).
- **Soft-delete & group deletion**: Deleting a message (or deleting a group when the sole last admin leaves) deletes the stored file, its thumbnail, and clears metadata (`410 GONE` on subsequent download attempts).
- **Orphan cleanup**: Unattached uploads older than `file.orphanTtlMinutes` (default `60` minutes) are periodically purged from both disk and the `attachments` table.
- **Rate limits**: `file.uploadRatePerMinute` (default `10` per user and per remote address) and `file.maxConcurrentUploadsPerUser` (default `2`).
