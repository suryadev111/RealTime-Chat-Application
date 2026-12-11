package com.surya.chat.service;

import com.surya.chat.dao.BlockDao;
import com.surya.chat.dao.UserDao;
import com.surya.chat.model.User;
import com.surya.chat.protocol.ErrorCodes;

import java.sql.SQLException;
import java.util.List;
import java.util.Set;

/**
 * Manages user blocking, unblocking, and symmetric block queries.
 */
public class BlockService {

    private final BlockDao blockDao;
    private final UserDao userDao;

    public BlockService(BlockDao blockDao, UserDao userDao) {
        this.blockDao = blockDao;
        this.userDao = userDao;
    }

    public void blockUser(User caller, String targetUsername) throws SQLException {
        if (caller.getUsername().equals(targetUsername)) {
            throw new ServiceException(ErrorCodes.BAD_REQUEST, "You cannot block yourself");
        }
        User target = userDao.findByUsername(targetUsername)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "User not found: " + targetUsername));
        blockDao.blockUser(caller.getId(), target.getId());
    }

    public void unblockUser(User caller, String targetUsername) throws SQLException {
        User target = userDao.findByUsername(targetUsername)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "User not found: " + targetUsername));
        blockDao.unblockUser(caller.getId(), target.getId());
    }

    public List<String> getBlockedUsers(User caller) throws SQLException {
        return blockDao.findBlockedUsernames(caller.getId());
    }

    public boolean isBlockedEitherWay(int userAId, int userBId) throws SQLException {
        return blockDao.isBlockedEitherWay(userAId, userBId);
    }

    public boolean isBlockedEitherWay(User caller, String targetUsername) throws SQLException {
        User target = userDao.findByUsername(targetUsername).orElse(null);
        if (target == null) {
            return false;
        }
        return blockDao.isBlockedEitherWay(caller.getId(), target.getId());
    }

    public Set<String> findBlockedEitherWayUsernames(int userId) throws SQLException {
        return blockDao.findBlockedEitherWayUsernames(userId);
    }
}
