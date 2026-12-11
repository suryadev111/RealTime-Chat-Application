package com.surya.chat.client.net;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * Tracks in-flight Protocol v2 requests by request {@code id}, supporting out-of-order
 * server replies and per-request timeouts.
 */
public class RequestTracker implements AutoCloseable {

    private static final Logger LOGGER = Logger.getLogger(RequestTracker.class.getName());
    public static final String TIMEOUT_MESSAGE = "The server did not respond. Check that it is running and up to date.";

    private final AtomicLong idSequence = new AtomicLong(0);
    private final ConcurrentHashMap<String, CompletableFuture<ServerMessage.Reply>> pending = new ConcurrentHashMap<>();
    private final ScheduledExecutorService timeoutScheduler;
    private final long defaultTimeoutMs;

    public RequestTracker() {
        this(10_000L);
    }

    public RequestTracker(long defaultTimeoutMs) {
        this.defaultTimeoutMs = defaultTimeoutMs;
        this.timeoutScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "chat-request-timeout");
            t.setDaemon(true);
            return t;
        });
    }

    public String nextId() {
        return String.valueOf(idSequence.incrementAndGet());
    }

    public CompletableFuture<ServerMessage.Reply> register(String id) {
        return register(id, defaultTimeoutMs);
    }

    public CompletableFuture<ServerMessage.Reply> register(String id, long timeoutMs) {
        CompletableFuture<ServerMessage.Reply> future = new CompletableFuture<>();
        pending.put(id, future);

        ScheduledFuture<?> timeoutTask = timeoutScheduler.schedule(() -> {
            CompletableFuture<ServerMessage.Reply> removed = pending.remove(id);
            if (removed != null && !removed.isDone()) {
                removed.completeExceptionally(new TimeoutException(TIMEOUT_MESSAGE));
            }
        }, timeoutMs, TimeUnit.MILLISECONDS);

        future.whenComplete((r, ex) -> timeoutTask.cancel(false));
        return future;
    }

    public boolean complete(ServerMessage.Reply reply) {
        if (reply.id() != null) {
            CompletableFuture<ServerMessage.Reply> future = pending.remove(reply.id());
            if (future != null) {
                future.complete(reply);
                return true;
            }
            return false;
        }
        if (!reply.ok()) {
            if (pending.size() == 1) {
                var it = pending.entrySet().iterator();
                if (it.hasNext()) {
                    Map.Entry<String, CompletableFuture<ServerMessage.Reply>> only = it.next();
                    if (pending.remove(only.getKey(), only.getValue())) {
                        only.getValue().complete(reply);
                        return true;
                    }
                }
            }
            LOGGER.warning("Received id-less error reply with " + pending.size()
                    + " pending requests: " + reply.message());
        }
        return false;
    }

    public void failAll(String reason) {
        IllegalStateException ex = new IllegalStateException(reason != null ? reason : "Disconnected");
        pending.forEach((id, future) -> {
            if (pending.remove(id, future)) {
                future.completeExceptionally(ex);
            }
        });
    }

    public int pendingCount() {
        return pending.size();
    }

    @Override
    public void close() {
        failAll("RequestTracker closed");
        timeoutScheduler.shutdownNow();
    }
}
