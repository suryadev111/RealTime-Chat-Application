package com.surya.chat.dao;

import com.surya.chat.db.Database;
import com.surya.chat.model.Group;
import com.surya.chat.model.Message;
import com.surya.chat.model.User;
import com.surya.chat.util.Config;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessageDaoTest {

    @TempDir
    Path tempDir;

    private Database database;
    private UserDao userDao;
    private GroupDao groupDao;
    private MessageDao messageDao;

    @BeforeEach
    void setUp() throws SQLException {
        String dbUrl = "jdbc:sqlite:" + tempDir.resolve("msg-test.db");
        database = new Database(Config.of(0, dbUrl, "", "", 1));
        database.initializeSqliteSchema();
        userDao = new UserDao(database);
        groupDao = new GroupDao(database);
        messageDao = new MessageDao(database);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    @Test
    void savesAndDeliversOfflineMessagesAndHistory() throws SQLException {
        User alice = userDao.create("alice", "hash1");
        User bob = userDao.create("bob", "hash2");

        Message m1 = messageDao.saveDirectMessage(alice.getId(), alice.getUsername(), bob.getId(), "hi bob", false);
        Message m2 = messageDao.saveDirectMessage(alice.getId(), alice.getUsername(), bob.getId(), "you there?", false);
        assertFalse(m1.isDelivered());

        List<Message> pending = messageDao.findUndeliveredDirectMessages(bob.getId());
        assertEquals(2, pending.size());

        messageDao.markAllDirectDelivered(List.of(m1.getId(), m2.getId()));
        assertTrue(messageDao.findUndeliveredDirectMessages(bob.getId()).isEmpty());

        List<Message> history = messageDao.findDirectHistory(alice.getId(), bob.getId(), 10);
        assertEquals(2, history.size());
        assertEquals("hi bob", history.get(0).getContent());
        assertEquals("you there?", history.get(1).getContent());
    }

    @Test
    void savesAndQueriesGroupHistory() throws SQLException {
        User alice = userDao.create("alice", "hash1");
        Group team = groupDao.createGroup("team", alice.getId());

        messageDao.saveGroupMessage(alice.getId(), alice.getUsername(), team.getId(), "hello team");
        List<Message> history = messageDao.findGroupHistory(team.getId(), alice.getId(), 10);
        assertEquals(1, history.size());
        assertEquals("hello team", history.get(0).getContent());
    }

    @Test
    void filtersGroupHistoryByLastJoinedAt() throws Exception {
        User alice = userDao.create("alice", "hash1");
        User bob = userDao.create("bob", "hash2");
        User charlie = userDao.create("charlie", "hash3");

        Group team = groupDao.createGroup("team", alice.getId());
        groupDao.addMember(team.getId(), bob.getId());
        Thread.sleep(15);

        messageDao.saveGroupMessage(alice.getId(), alice.getUsername(), team.getId(), "msg1-before-leave");
        Thread.sleep(15);

        // Bob leaves, misses two messages, then rejoins
        groupDao.removeMember(team.getId(), bob.getId());
        Thread.sleep(15);
        messageDao.saveGroupMessage(alice.getId(), alice.getUsername(), team.getId(), "msg2-missed");
        messageDao.saveGroupMessage(alice.getId(), alice.getUsername(), team.getId(), "msg3-missed");
        Thread.sleep(15);

        groupDao.addMember(team.getId(), bob.getId());
        groupDao.addMember(team.getId(), charlie.getId());
        Thread.sleep(15);

        messageDao.saveGroupMessage(alice.getId(), alice.getUsername(), team.getId(), "msg4-after-rejoin");

        // Bob sees none of the messages before his rejoin
        List<Message> bobHistory = messageDao.findGroupHistory(team.getId(), bob.getId(), 50);
        assertEquals(1, bobHistory.size());
        assertEquals("msg4-after-rejoin", bobHistory.get(0).getContent());

        // Charlie (late joiner) does not see older messages
        List<Message> charlieHistory = messageDao.findGroupHistory(team.getId(), charlie.getId(), 50);
        assertEquals(1, charlieHistory.size());
        assertEquals("msg4-after-rejoin", charlieHistory.get(0).getContent());

        // Alice (existing member) still sees everything since joining
        List<Message> aliceHistory = messageDao.findGroupHistory(team.getId(), alice.getId(), 50);
        assertEquals(4, aliceHistory.size());
    }
}
