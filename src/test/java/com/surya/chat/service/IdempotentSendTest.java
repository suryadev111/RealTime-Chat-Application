package com.surya.chat.service;

import com.surya.chat.dao.GroupDao;
import com.surya.chat.dao.MessageDao;
import com.surya.chat.dao.UserDao;
import com.surya.chat.db.Database;
import com.surya.chat.model.Message;
import com.surya.chat.model.User;
import com.surya.chat.network.SessionRegistry;
import com.surya.chat.util.Config;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class IdempotentSendTest {

    @TempDir
    Path tempDir;

    private Database database;
    private UserDao userDao;
    private MessageDao messageDao;
    private MessageService messageService;

    @BeforeEach
    void setUp() throws SQLException {
        String dbUrl = "jdbc:sqlite:" + tempDir.resolve("idempotent-test.db");
        database = new Database(Config.of(0, dbUrl, "", "", 1));
        database.migrate();
        userDao = new UserDao(database);
        GroupDao groupDao = new GroupDao(database);
        messageDao = new MessageDao(database);
        messageService = new MessageService(userDao, groupDao, messageDao, new SessionRegistry());
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    @Test
    void duplicateClientMsgIdStoresOnceAndReturnsSameId() throws SQLException {
        User alice = userDao.create("alice", "h1");
        User bob = userDao.create("bob", "h2");

        String clientId = UUID.randomUUID().toString();
        Message first = messageService.sendDirectMessage(alice, "bob", "hello", clientId);
        Message second = messageService.sendDirectMessage(alice, "bob", "hello", clientId);

        assertEquals(first.getId(), second.getId());
        assertEquals(1, messageDao.findDirectHistory(alice.getId(), bob.getId(), 50).size());

        // Different sender reusing the same clientMsgId gets a distinct row and id
        Message fromBob = messageService.sendDirectMessage(bob, "alice", "hey", clientId);
        assertNotEquals(first.getId(), fromBob.getId());
        assertEquals(2, messageDao.findDirectHistory(alice.getId(), bob.getId(), 50).size());
    }

    @Test
    void concurrentDuplicateSendsStoreOnlyOneRow() throws Exception {
        User alice = userDao.create("alice", "h1");
        User bob = userDao.create("bob", "h2");

        String clientId = UUID.randomUUID().toString();
        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);

        try {
            List<Callable<Long>> tasks = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                tasks.add(() -> {
                    ready.countDown();
                    go.await();
                    return messageService.sendDirectMessage(alice, "bob", "concurrent-msg", clientId).getId();
                });
            }

            List<Future<Long>> futures = new ArrayList<>();
            for (Callable<Long> task : tasks) {
                futures.add(pool.submit(task));
            }
            ready.await();
            go.countDown();

            Set<Long> returnedIds = new HashSet<>();
            for (Future<Long> f : futures) {
                returnedIds.add(f.get());
            }

            assertEquals(1, returnedIds.size());
            assertEquals(1, messageDao.findDirectHistory(alice.getId(), bob.getId(), 50).size());
        } finally {
            pool.shutdownNow();
        }
    }
}
