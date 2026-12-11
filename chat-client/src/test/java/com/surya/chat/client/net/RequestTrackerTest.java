package com.surya.chat.client.net;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestTrackerTest {

    @Test
    void correlatesOutOfOrderRepliesByRequestId() throws Exception {
        RequestTracker tracker = new RequestTracker();
        String id1 = tracker.nextId();
        String id2 = tracker.nextId();

        CompletableFuture<ServerMessage.Reply> f1 = tracker.register(id1, 5_000);
        CompletableFuture<ServerMessage.Reply> f2 = tracker.register(id2, 5_000);

        // Complete id2 before id1
        tracker.complete(new ServerMessage.Reply(id2, true, null, null, null, null, null, null, null, null, List.of("bob"), null, null));
        tracker.complete(new ServerMessage.Reply(id1, true, null, null, null, null, null, null, null, null, List.of("alice"), null, null));

        assertEquals(List.of("bob"), f2.get(1, TimeUnit.SECONDS).users());
        assertEquals(List.of("alice"), f1.get(1, TimeUnit.SECONDS).users());
    }

    @Test
    void timesOutUnansweredRequestsWithClearMessage() {
        RequestTracker tracker = new RequestTracker();
        String id = tracker.nextId();
        CompletableFuture<ServerMessage.Reply> future = tracker.register(id, 60);

        ExecutionException ex = assertThrows(ExecutionException.class, () -> future.get(2, TimeUnit.SECONDS));
        Throwable cause = assertInstanceOf(TimeoutException.class, ex.getCause());
        assertEquals(RequestTracker.TIMEOUT_MESSAGE, cause.getMessage());
    }

    @Test
    void completesPendingRequestOnErrorReplyWithId() throws Exception {
        RequestTracker tracker = new RequestTracker();
        String id = tracker.nextId();
        CompletableFuture<ServerMessage.Reply> future = tracker.register(id, 5_000);

        boolean matched = tracker.complete(new ServerMessage.Reply(
                id, false, "BAD_REQUEST", "Password must be 8 to 72 characters",
                null, null, null, null, null, null, null, null, null));

        assertTrue(matched);
        ServerMessage.Reply reply = future.get(1, TimeUnit.SECONDS);
        assertFalse(reply.ok());
        assertEquals("Password must be 8 to 72 characters", reply.message());
    }

    @Test
    void handlesIdLessErrorReplyOnlyWhenSingleRequestPending() throws Exception {
        RequestTracker tracker = new RequestTracker();
        String id1 = tracker.nextId();
        CompletableFuture<ServerMessage.Reply> f1 = tracker.register(id1, 5_000);

        // Single pending -> matched
        boolean singleMatched = tracker.complete(new ServerMessage.Reply(
                null, false, "BAD_REQUEST", "Invalid JSON",
                null, null, null, null, null, null, null, null, null));
        assertTrue(singleMatched);
        ServerMessage.Reply r1 = f1.get(1, TimeUnit.SECONDS);
        assertFalse(r1.ok());
        assertEquals("Invalid JSON", r1.message());

        // Multiple pending -> ignored (not matched)
        String id2 = tracker.nextId();
        String id3 = tracker.nextId();
        tracker.register(id2, 5_000);
        tracker.register(id3, 5_000);
        boolean multiMatched = tracker.complete(new ServerMessage.Reply(
                null, false, "BAD_REQUEST", "Invalid JSON",
                null, null, null, null, null, null, null, null, null));
        assertFalse(multiMatched);
        assertEquals(2, tracker.pendingCount());
        tracker.close();
    }
}
