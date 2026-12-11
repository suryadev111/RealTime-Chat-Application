package com.surya.chat.service;

import com.surya.chat.dao.UserDao;
import com.surya.chat.model.User;
import com.surya.chat.protocol.ErrorCodes;
import com.surya.chat.util.PasswordUtil;

import java.sql.SQLException;
import java.util.Optional;

/**
 * Handles user registration and credential verification.
 */
public class AuthService {

    private final UserDao userDao;

    public AuthService(UserDao userDao) {
        this.userDao = userDao;
    }

    public User register(String username, String password) throws SQLException {
        if (username == null || username.isBlank() || username.length() > 50) {
            throw new ServiceException(ErrorCodes.BAD_REQUEST, "Username must be between 1 and 50 characters");
        }
        if (password == null || password.length() < 4) {
            throw new ServiceException(ErrorCodes.BAD_REQUEST, "Password must be at least 4 characters");
        }
        if (userDao.findByUsername(username).isPresent()) {
            throw new ServiceException(ErrorCodes.USER_EXISTS, "Username already exists: " + username);
        }
        String hash = PasswordUtil.hash(password);
        return userDao.create(username, hash);
    }

    public User authenticate(String username, String password) throws SQLException {
        Optional<User> userOpt = userDao.findByUsername(username);
        if (userOpt.isEmpty()) {
            throw new ServiceException(ErrorCodes.INVALID_CREDENTIALS, "Invalid username or password");
        }
        User user = userOpt.get();
        if (!PasswordUtil.verify(password, user.getPasswordHash())) {
            throw new ServiceException(ErrorCodes.INVALID_CREDENTIALS, "Invalid username or password");
        }
        return user;
    }
}
