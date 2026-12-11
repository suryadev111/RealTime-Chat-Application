package com.surya.chat.network;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import com.surya.chat.model.Attachment;
import com.surya.chat.model.User;
import com.surya.chat.protocol.ErrorCodes;
import com.surya.chat.service.AttachmentService;
import com.surya.chat.service.ServiceException;
import com.surya.chat.service.SessionService;
import com.surya.chat.util.Config;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Separate bounded HTTP/HTTPS endpoint for streamed attachment uploads and authorized downloads.
 */
public final class FileHttpServer implements AutoCloseable {

    private static final Logger LOGGER = Logger.getLogger(FileHttpServer.class.getName());
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final HttpServer server;
    private final ExecutorService executor;
    private final SessionService sessionService;
    private final AttachmentService attachmentService;
    private final boolean tlsEnabled;

    public FileHttpServer(
            Config config,
            SSLContext sslContext,
            SessionService sessionService,
            AttachmentService attachmentService) throws IOException {
        this.sessionService = sessionService;
        this.attachmentService = attachmentService;
        this.tlsEnabled = config.isTlsEnabled() && sslContext != null;

        InetSocketAddress bindAddr = new InetSocketAddress(config.getFileHttpPort());
        if (this.tlsEnabled) {
            HttpsServer https = HttpsServer.create(bindAddr, 64);
            String[] protocols = config.getTlsProtocols();
            https.setHttpsConfigurator(new HttpsConfigurator(sslContext) {
                @Override
                public void configure(HttpsParameters params) {
                    var engine = sslContext.createSSLEngine();
                    var sslParams = sslContext.getDefaultSSLParameters();
                    if (protocols != null && protocols.length > 0) {
                        sslParams.setProtocols(protocols);
                    }
                    sslParams.setCipherSuites(engine.getEnabledCipherSuites());
                    params.setSSLParameters(sslParams);
                }
            });
            this.server = https;
        } else {
            this.server = HttpServer.create(bindAddr, 64);
        }

        int threads = Math.max(2, config.getFileHttpThreads());
        this.executor = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "file-http-worker");
            t.setDaemon(true);
            return t;
        });
        this.server.setExecutor(this.executor);
        this.server.createContext("/files/", this::handleRequest);
    }

    public void start() {
        server.start();
        LOGGER.info("FileHttpServer listening (" + (tlsEnabled ? "HTTPS" : "HTTP")
                + ") on " + server.getAddress());
    }

    public int getPort() {
        return server.getAddress().getPort();
    }

    public boolean isTlsEnabled() {
        return tlsEnabled;
    }

    private void handleRequest(HttpExchange exchange) throws IOException {
        try {
            User user = authenticate(exchange);
            if (user == null) {
                sendError(exchange, 401, ErrorCodes.UNAUTHORIZED, "Missing or invalid session token");
                return;
            }

            String method = exchange.getRequestMethod();
            String rawPath = exchange.getRequestURI().getRawPath();
            if (rawPath == null) {
                sendError(exchange, 404, ErrorCodes.NOT_FOUND, "Not found");
                return;
            }
            if (containsTraversal(rawPath)) {
                sendError(exchange, 400, ErrorCodes.BAD_REQUEST, "Invalid path");
                return;
            }

            if ("POST".equalsIgnoreCase(method) && "/files/upload".equals(rawPath)) {
                handleUpload(exchange, user);
            } else if ("GET".equalsIgnoreCase(method) && rawPath.startsWith("/files/")) {
                handleDownload(exchange, user, rawPath);
            } else {
                sendError(exchange, 404, ErrorCodes.NOT_FOUND, "Not found");
            }
        } catch (ServiceException se) {
            sendError(exchange, mapStatus(se.getErrorCode()), se.getErrorCode(), se.getMessage());
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "File HTTP request failed", e);
            sendError(exchange, 500, ErrorCodes.INTERNAL, "Internal server error");
        } finally {
            exchange.close();
        }
    }

    private void handleUpload(HttpExchange exchange, User user) throws Exception {
        String rawFilename = exchange.getRequestHeaders().getFirst("X-Filename");
        if (rawFilename != null) {
            try {
                rawFilename = URLDecoder.decode(rawFilename, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ignored) {
            }
        }
        long declaredLength = -1L;
        String cl = exchange.getRequestHeaders().getFirst("Content-Length");
        if (cl != null && !cl.isBlank()) {
            try {
                declaredLength = Long.parseLong(cl.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        String remoteAddress = exchange.getRemoteAddress() != null && exchange.getRemoteAddress().getAddress() != null
                ? exchange.getRemoteAddress().getAddress().getHostAddress()
                : null;

        Attachment att = attachmentService.uploadStream(
                user, remoteAddress, rawFilename, declaredLength, exchange.getRequestBody());

        ObjectNode root = MAPPER.createObjectNode();
        root.put("ok", true);
        ObjectNode attNode = root.putObject("attachment");
        attNode.put("id", att.id());
        attNode.put("name", att.originalName());
        attNode.put("mime", att.mimeType());
        attNode.put("size", att.sizeBytes());
        attNode.put("hasThumb", att.thumbStoredName() != null && !att.thumbStoredName().isEmpty());
        sendJson(exchange, 201, root);
    }

    private void handleDownload(HttpExchange exchange, User user, String rawPath) throws Exception {
        String rest = rawPath.substring("/files/".length());
        boolean thumb = false;
        String id;
        if (rest.endsWith("/thumb")) {
            thumb = true;
            id = rest.substring(0, rest.length() - "/thumb".length());
        } else {
            id = rest;
        }
        if (id.isEmpty() || id.contains("/") || id.contains("\\") || id.contains("..")) {
            sendError(exchange, 404, ErrorCodes.NOT_FOUND, "Attachment not found");
            return;
        }

        AttachmentService.DownloadTarget target = attachmentService.authorizeAndGetDownload(user, id, thumb);
        long size = Files.size(target.filePath());

        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", target.attachment().mimeType());
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Cache-Control", "private, max-age=300");
        String encodedName = URLEncoder.encode(target.attachment().originalName(), StandardCharsets.UTF_8)
                .replace("+", "%20");
        String dispositionType = target.inlinePreview() ? "inline" : "attachment";
        headers.set("Content-Disposition", dispositionType + "; filename*=UTF-8''" + encodedName);

        exchange.sendResponseHeaders(200, size);
        try (InputStream in = Files.newInputStream(target.filePath());
             OutputStream out = exchange.getResponseBody()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) {
                    out.write(buf, 0, n);
                }
            }
        }
    }

    private User authenticate(HttpExchange exchange) {
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = auth.substring(7).trim();
        if (token.isEmpty()) {
            return null;
        }
        try {
            Optional<User> user = sessionService.validateToken(token);
            return user.orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean containsTraversal(String rawPath) {
        String lower = rawPath.toLowerCase();
        return lower.contains("..") || lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c")
                || rawPath.contains("\\");
    }

    private static int mapStatus(String errorCode) {
        if (errorCode == null) {
            return 500;
        }
        return switch (errorCode) {
            case ErrorCodes.UNAUTHORIZED -> 401;
            case ErrorCodes.FORBIDDEN -> 403;
            case ErrorCodes.NOT_FOUND -> 404;
            case ErrorCodes.GONE -> 410;
            case ErrorCodes.FILE_TOO_LARGE -> 413;
            case ErrorCodes.UNSUPPORTED_TYPE -> 415;
            case ErrorCodes.RATE_LIMITED -> 429;
            case ErrorCodes.EMPTY_FILE, ErrorCodes.INVALID_FILE, ErrorCodes.BAD_REQUEST -> 400;
            default -> 500;
        };
    }

    private static void sendError(HttpExchange exchange, int status, String code, String message) throws IOException {
        exchange.getResponseHeaders().set("Connection", "close");
        ObjectNode node = MAPPER.createObjectNode();
        node.put("ok", false);
        node.put("error", code);
        node.put("message", message != null ? message : code);
        sendJson(exchange, status, node);
    }

    private static void sendJson(HttpExchange exchange, int status, ObjectNode node) throws IOException {
        byte[] bytes = MAPPER.writeValueAsBytes(node);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
