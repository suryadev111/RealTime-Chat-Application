package com.surya.chat.util;

import org.mindrot.jbcrypt.BCrypt;

/**
 * Password hashing and verification utility backed by BCrypt.
 */
public final class PasswordUtil {

    private static final int BCRYPT_COST = 12;

    private PasswordUtil() {
    }

    public static String hash(String plainPassword) {
        if (plainPassword == null || plainPassword.isEmpty()) {
            throw new IllegalArgumentException("Password must not be empty");
        }
        return BCrypt.hashpw(plainPassword, BCrypt.gensalt(BCRYPT_COST));
    }

    public static boolean verify(String plainPassword, String passwordHash) {
        if (plainPassword == null || passwordHash == null || passwordHash.isEmpty()) {
            return false;
        }
        return BCrypt.checkpw(plainPassword, passwordHash);
    }
}
