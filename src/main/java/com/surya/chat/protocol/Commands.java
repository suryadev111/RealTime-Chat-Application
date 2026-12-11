package com.surya.chat.protocol;

/**
 * Protocol v2 command types, event names, and limits.
 */
public final class Commands {

    private Commands() {
    }

    public static final int PROTOCOL_VERSION = 2;
    public static final int MAX_LINE_BYTES = 64 * 1024;
    public static final int HANDSHAKE_TIMEOUT_MS = 10_000;

    // Client-to-server request types
    public static final String HELLO = "HELLO";
    public static final String REGISTER = "REGISTER";
    public static final String LOGIN = "LOGIN";
    public static final String RESUME = "RESUME";
    public static final String LOGOUT = "LOGOUT";
    public static final String USERS = "USERS";
    public static final String ALL_USERS = "ALL_USERS";
    public static final String GROUPS = "GROUPS";
    public static final String SEND_MESSAGE = "SEND_MESSAGE";
    public static final String EDIT_MESSAGE = "EDIT_MESSAGE";
    public static final String DELETE_MESSAGE = "DELETE_MESSAGE";
    public static final String MARK_DELIVERED = "MARK_DELIVERED";
    public static final String MARK_READ = "MARK_READ";
    public static final String SET_PRIVACY = "SET_PRIVACY";
    public static final String TYPING = "TYPING";
    public static final String REACT = "REACT";
    public static final String HISTORY = "HISTORY";
    public static final String GROUP_CREATE = "GROUP_CREATE";
    public static final String GROUP_JOIN = "GROUP_JOIN";
    public static final String GROUP_LEAVE = "GROUP_LEAVE";
    public static final String GROUP_SET_ROLE = "GROUP_SET_ROLE";
    public static final String GROUP_ADD_MEMBER = "GROUP_ADD_MEMBER";
    public static final String GROUP_REMOVE_MEMBER = "GROUP_REMOVE_MEMBER";
    public static final String GROUP_MEMBERS = "GROUP_MEMBERS";
    public static final String GROUP_INVITE_GET = "GROUP_INVITE_GET";
    public static final String GROUP_INVITE_REGENERATE = "GROUP_INVITE_REGENERATE";
    public static final String GROUP_JOIN_BY_CODE = "GROUP_JOIN_BY_CODE";
    public static final String GROUP_PIN = "GROUP_PIN";
    public static final String GROUP_PINS = "GROUP_PINS";
    public static final String GROUP_MUTE = "GROUP_MUTE";
    public static final String GROUP_UPDATE_INFO = "GROUP_UPDATE_INFO";
    public static final String BLOCK_USER = "BLOCK_USER";
    public static final String UNBLOCK_USER = "UNBLOCK_USER";
    public static final String BLOCKED_LIST = "BLOCKED_LIST";
    public static final String SEARCH_USERS = "SEARCH_USERS";
    public static final String SEARCH_MESSAGES = "SEARCH_MESSAGES";
    public static final String SET_CONVERSATION_SETTINGS = "SET_CONVERSATION_SETTINGS";
    public static final String CONVERSATION_SETTINGS_LIST = "CONVERSATION_SETTINGS_LIST";
    public static final String CHANGE_PASSWORD = "CHANGE_PASSWORD";
    public static final String LOGOUT_OTHER_SESSIONS = "LOGOUT_OTHER_SESSIONS";
    public static final String SESSIONS_LIST = "SESSIONS_LIST";
    public static final String GET_PROFILE = "GET_PROFILE";
    public static final String UPDATE_PROFILE = "UPDATE_PROFILE";
    public static final String GET_PREFERENCES = "GET_PREFERENCES";
    public static final String SET_PREFERENCES = "SET_PREFERENCES";
    public static final String PING = "PING";

    // Server-to-client event types
    public static final String EVENT_MESSAGE = "MESSAGE";
    public static final String EVENT_MESSAGE_EDITED = "MESSAGE_EDITED";
    public static final String EVENT_MESSAGE_DELETED = "MESSAGE_DELETED";
    public static final String EVENT_RECEIPT = "RECEIPT";
    public static final String EVENT_TYPING = "TYPING";
    public static final String EVENT_REACTION = "REACTION";
    public static final String EVENT_GROUP_UPDATE = "GROUP_UPDATE";
    public static final String EVENT_STATUS = "STATUS";
    public static final String EVENT_CONVERSATION_SETTINGS = "CONVERSATION_SETTINGS_UPDATED";
    public static final String EVENT_SESSION_REVOKED = "SESSION_REVOKED";
    public static final String EVENT_IDLE_TIMEOUT = "IDLE_TIMEOUT";

    // Conversation prefixes
    public static final String CONV_USER_PREFIX = "user:";
    public static final String CONV_GROUP_PREFIX = "group:";
}
