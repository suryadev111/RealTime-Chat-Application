package com.surya.chat.protocol;

/**
 * Protocol command names, response prefixes, and formatting constants.
 */
public final class Commands {

    private Commands() {
    }

    public static final String DELIMITER = "|";
    public static final String DELIMITER_REGEX = "\\|";

    // Client-to-server commands
    public static final String REGISTER = "REGISTER";
    public static final String LOGIN = "LOGIN";
    public static final String MSG = "MSG";
    public static final String GROUP_CREATE = "GROUP_CREATE";
    public static final String GROUP_JOIN = "GROUP_JOIN";
    public static final String GROUP_LEAVE = "GROUP_LEAVE";
    public static final String GROUP_MSG = "GROUP_MSG";
    public static final String HISTORY = "HISTORY";
    public static final String USERS = "USERS";
    public static final String ALL_USERS = "ALL_USERS";
    public static final String GROUPS = "GROUPS";
    public static final String LOGOUT = "LOGOUT";

    // Server-to-client responses
    public static final String OK = "OK";
    public static final String ERROR = "ERROR";
    public static final String STATUS = "STATUS";

    // Presence states
    public static final String ONLINE = "ONLINE";
    public static final String OFFLINE = "OFFLINE";
}
