package com.surya.chat.client.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.surya.chat.client.model.SessionState;
import com.surya.chat.client.net.ServerMessage.AttachmentItem;
import com.surya.chat.client.net.SslContextFactory;
import javafx.application.Platform;
import javafx.scene.image.Image;

import javax.net.ssl.SSLContext;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.DoubleConsumer;

/**
 * Streams file uploads, downloads, and thumbnail fetches over the dedicated HTTP(S) endpoint.
 */
public class FileTransferService {

    public static final long CLIENT_MAX_BYTES = 10L * 1024L * 1024L;
    public static final Set<String> ALLOWED_EXTENSIONS = Set.of("jpg", "jpeg", "png", "pdf", "docx", "txt");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static final class CancellationToken {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);

        public void cancel() {
            cancelled.set(true);
        }

        public boolean isCancelled() {
            return cancelled.get();
        }
    }

    public static final class TransferException extends RuntimeException {
        private final String errorCode;

        public TransferException(String errorCode, String message) {
            super(message);
            this.errorCode = errorCode;
        }

        public String getErrorCode() {
            return errorCode;
        }
    }

    private final SessionState sessionState;
    private final ExecutorService executor;
    private final ConcurrentHashMap<String, Image> thumbCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CompletableFuture<Image>> inflightThumbs = new ConcurrentHashMap<>();

    public FileTransferService(SessionState sessionState) {
        this.sessionState = sessionState;
        this.executor = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "file-transfer-worker");
            t.setDaemon(true);
            return t;
        });
    }

    public static String validateClientPrecheck(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return "Selected file does not exist.";
        }
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String ext = (dot > 0 && dot < name.length() - 1) ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            return "UNSUPPORTED_TYPE: Allowed types are JPG, JPEG, PNG, PDF, DOCX, TXT.";
        }
        try {
            long size = Files.size(file);
            if (size <= 0) {
                return "EMPTY_FILE: File is empty (0 bytes).";
            }
            if (size > CLIENT_MAX_BYTES) {
                return "FILE_TOO_LARGE: File exceeds the 10 MB limit.";
            }
        } catch (IOException e) {
            return "Unable to read file: " + e.getMessage();
        }
        return null;
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    public CompletableFuture<AttachmentItem> uploadFile(
            Path file,
            DoubleConsumer onProgress,
            CancellationToken cancelToken) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                if (cancelToken != null && cancelToken.isCancelled()) {
                    throw new TransferException("CANCELLED", "Upload cancelled");
                }
                long total = Files.size(file);
                HttpClient client = buildHttpClient();
                String encodedName = URLEncoder.encode(file.getFileName().toString(), StandardCharsets.UTF_8)
                        .replace("+", "%20");
                URI uri = URI.create(baseUrl() + "/files/upload");

                HttpRequest.BodyPublisher body = HttpRequest.BodyPublishers.ofInputStream(() -> {
                    try {
                        return new ProgressInputStream(Files.newInputStream(file), total, onProgress, cancelToken);
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                });

                HttpRequest req = HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofMinutes(2))
                        .header("Authorization", "Bearer " + sessionState.getSessionToken())
                        .header("X-Filename", encodedName)
                        .header("Content-Type", "application/octet-stream")
                        .POST(body)
                        .build();

                HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (cancelToken != null && cancelToken.isCancelled()) {
                    throw new TransferException("CANCELLED", "Upload cancelled");
                }
                JsonNode root = MAPPER.readTree(resp.body());
                if (resp.statusCode() >= 200 && resp.statusCode() < 300 && root.path("ok").asBoolean(false)) {
                    JsonNode att = root.path("attachment");
                    return new AttachmentItem(
                            att.path("id").asText(),
                            att.path("name").asText(),
                            att.path("mime").asText(),
                            att.path("size").asLong(),
                            att.path("hasThumb").asBoolean(false)
                    );
                }
                String code = root.path("error").asText("INTERNAL");
                String msg = root.path("message").asText("Upload failed (" + code + ")");
                throw new TransferException(code, code + ": " + msg);
            } catch (TransferException te) {
                throw te;
            } catch (Exception e) {
                if (cancelToken != null && cancelToken.isCancelled()) {
                    throw new TransferException("CANCELLED", "Upload cancelled");
                }
                throw new TransferException("NETWORK_ERROR", e.getMessage() != null ? e.getMessage() : "Upload failed");
            }
        }, executor);
    }

    public CompletableFuture<Image> loadThumbnail(String attachmentId) {
        return loadImage(attachmentId, true);
    }

    public CompletableFuture<Image> loadFullImage(String attachmentId) {
        return loadImage(attachmentId, false);
    }

    private CompletableFuture<Image> loadImage(String attachmentId, boolean thumb) {
        String key = (thumb ? "t:" : "f:") + attachmentId;
        Image cached = thumbCache.get(key);
        if (cached != null) {
            return CompletableFuture.completedFuture(cached);
        }
        return inflightThumbs.computeIfAbsent(key, k -> CompletableFuture.supplyAsync(() -> {
            try {
                HttpClient client = buildHttpClient();
                URI uri = URI.create(baseUrl() + "/files/" + attachmentId + (thumb ? "/thumb" : ""));
                HttpRequest req = HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofSeconds(30))
                        .header("Authorization", "Bearer " + sessionState.getSessionToken())
                        .GET()
                        .build();
                HttpResponse<byte[]> resp = client.send(req, HttpResponse.BodyHandlers.ofByteArray());
                if (resp.statusCode() != 200) {
                    throw new TransferException(mapHttpError(resp.statusCode(), resp.body()),
                            "Failed to load image (" + resp.statusCode() + ")");
                }
                Image img = new Image(new ByteArrayInputStream(resp.body()));
                if (!img.isError()) {
                    thumbCache.put(key, img);
                }
                return img;
            } catch (TransferException te) {
                throw te;
            } catch (Exception e) {
                throw new TransferException("NETWORK_ERROR", e.getMessage() != null ? e.getMessage() : "Image load failed");
            } finally {
                inflightThumbs.remove(key);
            }
        }, executor));
    }

    public CompletableFuture<Path> downloadToFile(
            String attachmentId,
            Path destination,
            DoubleConsumer onProgress,
            CancellationToken cancelToken) {
        return CompletableFuture.supplyAsync(() -> {
            Path temp = destination.resolveSibling(destination.getFileName().toString() + ".part");
            try {
                if (cancelToken != null && cancelToken.isCancelled()) {
                    throw new TransferException("CANCELLED", "Download cancelled");
                }
                HttpClient client = buildHttpClient();
                URI uri = URI.create(baseUrl() + "/files/" + attachmentId);
                HttpRequest req = HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofMinutes(2))
                        .header("Authorization", "Bearer " + sessionState.getSessionToken())
                        .GET()
                        .build();

                HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
                if (resp.statusCode() != 200) {
                    byte[] errBytes = resp.body().readAllBytes();
                    String msg = extractErrorMessage(resp.statusCode(), errBytes);
                    throw new TransferException(mapHttpError(resp.statusCode(), errBytes), msg);
                }

                long total = resp.headers().firstValueAsLong("Content-Length").orElse(-1L);
                long received = 0L;
                byte[] buf = new byte[8192];
                try (InputStream in = resp.body(); OutputStream out = Files.newOutputStream(temp)) {
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        if (cancelToken != null && cancelToken.isCancelled()) {
                            throw new TransferException("CANCELLED", "Download cancelled");
                        }
                        if (n == 0) {
                            continue;
                        }
                        out.write(buf, 0, n);
                        received += n;
                        if (onProgress != null && total > 0) {
                            double pct = Math.min(1.0, (double) received / total);
                            Platform.runLater(() -> onProgress.accept(pct));
                        }
                    }
                }
                Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING);
                return destination;
            } catch (TransferException te) {
                deleteQuietly(temp);
                throw te;
            } catch (Exception e) {
                deleteQuietly(temp);
                if (cancelToken != null && cancelToken.isCancelled()) {
                    throw new TransferException("CANCELLED", "Download cancelled");
                }
                throw new TransferException("NETWORK_ERROR", e.getMessage() != null ? e.getMessage() : "Download failed");
            }
        }, executor);
    }

    public void shutdown() {
        executor.shutdownNow();
    }

    private String baseUrl() {
        String scheme = sessionState.isTlsEnabled() ? "https" : "http";
        return scheme + "://" + sessionState.getServerHost() + ":" + sessionState.getFilePort();
    }

    private HttpClient buildHttpClient() throws Exception {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10));
        if (sessionState.isTlsEnabled()) {
            String cert = sessionState.getTrustedCertPath();
            SSLContext ctx = SslContextFactory.create(cert != null && !cert.isBlank() ? cert : null);
            builder.sslContext(ctx);
        }
        return builder.build();
    }

    private static String mapHttpError(int status, byte[] body) {
        try {
            JsonNode n = MAPPER.readTree(body);
            if (n.has("error")) {
                return n.get("error").asText();
            }
        } catch (Exception ignored) {
        }
        return switch (status) {
            case 401 -> "UNAUTHORIZED";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            case 410 -> "GONE";
            case 413 -> "FILE_TOO_LARGE";
            case 415 -> "UNSUPPORTED_TYPE";
            case 429 -> "RATE_LIMITED";
            default -> "HTTP_" + status;
        };
    }

    private static String extractErrorMessage(int status, byte[] body) {
        try {
            JsonNode n = MAPPER.readTree(body);
            String code = n.path("error").asText("");
            String msg = n.path("message").asText("");
            if (!code.isEmpty()) {
                return code + (msg.isEmpty() ? "" : ": " + msg);
            }
        } catch (Exception ignored) {
        }
        return "Transfer failed (HTTP " + status + ")";
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
        }
    }

    private static final class ProgressInputStream extends FilterInputStream {
        private final long total;
        private final DoubleConsumer onProgress;
        private final CancellationToken cancelToken;
        private long sent = 0L;
        private long lastNotifyMs = 0L;

        private ProgressInputStream(InputStream in, long total, DoubleConsumer onProgress, CancellationToken cancelToken) {
            super(in);
            this.total = total;
            this.onProgress = onProgress;
            this.cancelToken = cancelToken;
        }

        @Override
        public int read() throws IOException {
            checkCancel();
            int b = super.read();
            if (b >= 0) {
                advance(1);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            checkCancel();
            int n = super.read(b, off, len);
            if (n > 0) {
                advance(n);
            }
            return n;
        }

        private void checkCancel() throws IOException {
            if (cancelToken != null && cancelToken.isCancelled()) {
                throw new IOException("Upload cancelled");
            }
        }

        private void advance(int n) {
            sent += n;
            if (onProgress != null && total > 0) {
                long now = System.currentTimeMillis();
                if (now - lastNotifyMs >= 40 || sent >= total) {
                    lastNotifyMs = now;
                    double pct = Math.min(1.0, (double) sent / total);
                    Platform.runLater(() -> onProgress.accept(pct));
                }
            }
        }
    }
}
