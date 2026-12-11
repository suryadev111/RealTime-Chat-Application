package com.surya.chat.network;

import com.surya.chat.dao.UserDao;
import com.surya.chat.model.Group;
import com.surya.chat.model.Message;
import com.surya.chat.model.User;
import com.surya.chat.protocol.Commands;
import com.surya.chat.protocol.ErrorCodes;
import com.surya.chat.protocol.JsonCodec;
import com.surya.chat.protocol.ProtocolParser.ParsedCommand;
import com.surya.chat.service.AccountService;
import com.surya.chat.service.AuthService;
import com.surya.chat.service.BlockService;
import com.surya.chat.service.GroupService;
import com.surya.chat.service.MessageService;
import com.surya.chat.service.PresenceService;
import com.surya.chat.service.ServiceException;
import com.surya.chat.service.SessionService;
import com.surya.chat.service.TypingService;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Enforces central authorization policies and routes validated Protocol v2 commands to services.
 */
public class CommandRouter {

    private static final Logger LOGGER = Logger.getLogger(CommandRouter.class.getName());

    public enum Policy {
        PUBLIC_AFTER_HELLO,
        AUTHENTICATED,
        MEMBER_OF_CONVERSATION,
        ADMIN_OF_GROUP,
        GROUP_ADMIN_LATER
    }

    private static final Map<String, Policy> POLICY_TABLE = Map.ofEntries(
            Map.entry(Commands.HELLO, Policy.PUBLIC_AFTER_HELLO),
            Map.entry(Commands.PING, Policy.PUBLIC_AFTER_HELLO),
            Map.entry(Commands.REGISTER, Policy.PUBLIC_AFTER_HELLO),
            Map.entry(Commands.LOGIN, Policy.PUBLIC_AFTER_HELLO),
            Map.entry(Commands.RESUME, Policy.PUBLIC_AFTER_HELLO),
            Map.entry(Commands.LOGOUT, Policy.AUTHENTICATED),
            Map.entry(Commands.USERS, Policy.AUTHENTICATED),
            Map.entry(Commands.ALL_USERS, Policy.AUTHENTICATED),
            Map.entry(Commands.GROUPS, Policy.AUTHENTICATED),
            Map.entry(Commands.GROUP_CREATE, Policy.AUTHENTICATED),
            Map.entry(Commands.GROUP_JOIN, Policy.AUTHENTICATED),
            Map.entry(Commands.GROUP_JOIN_BY_CODE, Policy.AUTHENTICATED),
            Map.entry(Commands.SET_PRIVACY, Policy.AUTHENTICATED),
            Map.entry(Commands.SEND_MESSAGE, Policy.MEMBER_OF_CONVERSATION),
            Map.entry(Commands.EDIT_MESSAGE, Policy.MEMBER_OF_CONVERSATION),
            Map.entry(Commands.DELETE_MESSAGE, Policy.MEMBER_OF_CONVERSATION),
            Map.entry(Commands.MARK_DELIVERED, Policy.MEMBER_OF_CONVERSATION),
            Map.entry(Commands.MARK_READ, Policy.MEMBER_OF_CONVERSATION),
            Map.entry(Commands.TYPING, Policy.MEMBER_OF_CONVERSATION),
            Map.entry(Commands.REACT, Policy.MEMBER_OF_CONVERSATION),
            Map.entry(Commands.HISTORY, Policy.MEMBER_OF_CONVERSATION),
            Map.entry(Commands.GROUP_LEAVE, Policy.MEMBER_OF_CONVERSATION),
            Map.entry(Commands.GROUP_MEMBERS, Policy.MEMBER_OF_CONVERSATION),
            Map.entry(Commands.GROUP_PINS, Policy.MEMBER_OF_CONVERSATION),
            Map.entry(Commands.GROUP_MUTE, Policy.MEMBER_OF_CONVERSATION),
            Map.entry(Commands.GROUP_SET_ROLE, Policy.ADMIN_OF_GROUP),
            Map.entry(Commands.GROUP_ADD_MEMBER, Policy.ADMIN_OF_GROUP),
            Map.entry(Commands.GROUP_REMOVE_MEMBER, Policy.ADMIN_OF_GROUP),
            Map.entry(Commands.GROUP_INVITE_GET, Policy.ADMIN_OF_GROUP),
            Map.entry(Commands.GROUP_INVITE_REGENERATE, Policy.ADMIN_OF_GROUP),
            Map.entry(Commands.GROUP_PIN, Policy.ADMIN_OF_GROUP),
            Map.entry(Commands.GROUP_UPDATE_INFO, Policy.ADMIN_OF_GROUP),
            Map.entry(Commands.BLOCK_USER, Policy.AUTHENTICATED),
            Map.entry(Commands.UNBLOCK_USER, Policy.AUTHENTICATED),
            Map.entry(Commands.BLOCKED_LIST, Policy.AUTHENTICATED),
            Map.entry(Commands.SEARCH_USERS, Policy.AUTHENTICATED),
            Map.entry(Commands.SEARCH_MESSAGES, Policy.MEMBER_OF_CONVERSATION),
            Map.entry(Commands.SET_CONVERSATION_SETTINGS, Policy.AUTHENTICATED),
            Map.entry(Commands.CONVERSATION_SETTINGS_LIST, Policy.AUTHENTICATED),
            Map.entry(Commands.CHANGE_PASSWORD, Policy.AUTHENTICATED),
            Map.entry(Commands.LOGOUT_OTHER_SESSIONS, Policy.AUTHENTICATED),
            Map.entry(Commands.SESSIONS_LIST, Policy.AUTHENTICATED),
            Map.entry(Commands.GET_PROFILE, Policy.AUTHENTICATED),
            Map.entry(Commands.UPDATE_PROFILE, Policy.AUTHENTICATED),
            Map.entry(Commands.GET_PREFERENCES, Policy.AUTHENTICATED),
            Map.entry(Commands.SET_PREFERENCES, Policy.AUTHENTICATED)
    );

    private final SessionRegistry sessionRegistry;
    private final AuthService authService;
    private final MessageService messageService;
    private final GroupService groupService;
    private final PresenceService presenceService;
    private final SessionService sessionService;
    private final UserDao userDao;
    private final TypingService typingService;
    private final RateLimiter rateLimiter;
    private final ConnectionLimiter connectionLimiter;
    private AccountService accountService;
    private BlockService blockService;

    public CommandRouter(
            SessionRegistry sessionRegistry,
            AuthService authService,
            MessageService messageService,
            GroupService groupService,
            PresenceService presenceService,
            SessionService sessionService,
            RateLimiter rateLimiter,
            ConnectionLimiter connectionLimiter) {
        this(sessionRegistry, authService, messageService, groupService, presenceService, sessionService,
                null, null, rateLimiter, connectionLimiter);
    }

    public CommandRouter(
            SessionRegistry sessionRegistry,
            AuthService authService,
            MessageService messageService,
            GroupService groupService,
            PresenceService presenceService,
            SessionService sessionService,
            UserDao userDao,
            TypingService typingService,
            RateLimiter rateLimiter,
            ConnectionLimiter connectionLimiter) {
        this.sessionRegistry = sessionRegistry;
        this.authService = authService;
        this.messageService = messageService;
        this.groupService = groupService;
        this.presenceService = presenceService;
        this.sessionService = sessionService;
        this.userDao = userDao;
        this.typingService = typingService;
        this.rateLimiter = rateLimiter;
        this.connectionLimiter = connectionLimiter;
    }

    public void setPeopleSearchSupport(AccountService accountService, BlockService blockService) {
        this.accountService = accountService;
        this.blockService = blockService;
    }

    public void onConnectionClosed(ClientHandler handler, User user) {
        if (typingService != null) {
            typingService.clearTypingForConnection(handler, user);
        }
    }

    public static Policy getPolicy(String commandType) {
        return POLICY_TABLE.get(commandType);
    }

    public static Map<String, Policy> getPolicyTable() {
        return POLICY_TABLE;
    }

    /**
     * Enforces handshake, authorization policy, and rate limits, then dispatches to services.
     * Returns {@code true} to keep the connection open, or {@code false} to close it.
     */
    public boolean route(ClientHandler handler, ParsedCommand cmd) {
        String remoteAddr = handler.getRemoteHostAddress();
        try {
            if (!handler.isHandshaken()) {
                if (!Commands.HELLO.equals(cmd.type()) || cmd.protocol() != Commands.PROTOCOL_VERSION) {
                    LOGGER.warning("Rejected invalid handshake from " + remoteAddr);
                    handler.send(JsonCodec.error(cmd.id(), ErrorCodes.UNSUPPORTED_PROTOCOL,
                            "Unsupported protocol version; expected HELLO with protocol 2"));
                    return false;
                }
                try {
                    handler.setClientLabel(cmd.client());
                    handler.markHandshaken();
                } catch (IOException e) {
                    handler.send(JsonCodec.error(cmd.id(), ErrorCodes.INTERNAL, "Internal server error"));
                    return false;
                }
                handler.send(JsonCodec.okHello(cmd.id()));
                return true;
            }

            if (Commands.HELLO.equals(cmd.type())) {
                handler.send(JsonCodec.error(cmd.id(), ErrorCodes.BAD_REQUEST, "Handshake already completed"));
                return true;
            }

            if (Commands.PING.equals(cmd.type())) {
                handler.send(JsonCodec.ok(cmd.id()));
                return true;
            }

            Policy policy = POLICY_TABLE.get(cmd.type());
            if (policy == null) {
                handler.send(JsonCodec.error(cmd.id(), ErrorCodes.BAD_REQUEST, "Unsupported command: " + cmd.type()));
                return true;
            }

            User currentUser = handler.getAuthenticatedUser();
            if (policy != Policy.PUBLIC_AFTER_HELLO && currentUser == null) {
                LOGGER.warning("Unauthenticated " + cmd.type() + " attempt from " + remoteAddr);
                handler.send(JsonCodec.error(cmd.id(), ErrorCodes.UNAUTHENTICATED, "Login required"));
                return true;
            }

            if (policy == Policy.MEMBER_OF_CONVERSATION) {
                enforceConversationMembership(currentUser, cmd);
            } else if (policy == Policy.ADMIN_OF_GROUP) {
                groupService.requireAdmin(currentUser, cmd.groupName());
            }

            if (currentUser == null) {
                return handleUnauthenticated(handler, cmd, remoteAddr);
            }
            return handleAuthenticated(handler, currentUser, cmd, remoteAddr);
        } catch (ServiceException e) {
            if (ErrorCodes.NOT_A_MEMBER.equals(e.getErrorCode()) || ErrorCodes.FORBIDDEN.equals(e.getErrorCode())) {
                LOGGER.warning("Forbidden/non-member access by " + handler.getUsername()
                        + " from " + remoteAddr + " on " + cmd.type() + ": " + e.getMessage());
            }
            handler.send(JsonCodec.error(cmd.id(), e.getErrorCode(), e.getMessage()));
            return !Commands.LOGIN.equals(cmd.type());
        } catch (IllegalArgumentException e) {
            handler.send(JsonCodec.error(cmd.id(), ErrorCodes.BAD_REQUEST, e.getMessage()));
            return true;
        } catch (SQLException e) {
            LOGGER.log(Level.SEVERE, "Database error handling command " + cmd.type(), e);
            handler.send(JsonCodec.error(cmd.id(), ErrorCodes.INTERNAL, "Internal server error"));
            return true;
        }
    }

    private void enforceConversationMembership(User user, ParsedCommand cmd) throws SQLException {
        if (Commands.EDIT_MESSAGE.equals(cmd.type())
                || Commands.DELETE_MESSAGE.equals(cmd.type())
                || Commands.REACT.equals(cmd.type())) {
            messageService.requireConversationAccess(user, cmd.messageId());
            return;
        }
        if (Commands.MARK_DELIVERED.equals(cmd.type())) {
            // Per-message membership is enforced inside messageService.markDelivered
            return;
        }
        if (Commands.GROUP_LEAVE.equals(cmd.type())
                || Commands.GROUP_MEMBERS.equals(cmd.type())
                || Commands.GROUP_PINS.equals(cmd.type())
                || Commands.GROUP_MUTE.equals(cmd.type())) {
            groupService.requireMembership(user, cmd.groupName());
            return;
        }
        String conv = cmd.conversation();
        if (conv != null && conv.startsWith(Commands.CONV_GROUP_PREFIX)) {
            String groupName = conv.substring(Commands.CONV_GROUP_PREFIX.length());
            groupService.requireMembership(user, groupName);
        } else if (conv != null && conv.startsWith(Commands.CONV_USER_PREFIX)
                && (Commands.SEND_MESSAGE.equals(cmd.type()) || Commands.TYPING.equals(cmd.type()))
                && blockService != null && userDao != null) {
            String otherUsername = conv.substring(Commands.CONV_USER_PREFIX.length());
            User other = userDao.findByUsername(otherUsername).orElse(null);
            if (other != null && blockService.isBlockedEitherWay(user.getId(), other.getId())) {
                throw new ServiceException(ErrorCodes.BLOCKED, "Message could not be delivered");
            }
        }
    }

    private boolean handleUnauthenticated(ClientHandler handler, ParsedCommand cmd, String remoteAddr) throws SQLException {
        switch (cmd.type()) {
            case Commands.REGISTER -> {
                long retryAfter = rateLimiter.checkAndRecordRegister(remoteAddr);
                if (retryAfter > 0) {
                    LOGGER.warning("Registration rate limit exceeded from " + remoteAddr);
                    handler.send(JsonCodec.rateLimited(cmd.id(), retryAfter,
                            "Too many registration attempts. Please try again later."));
                    return true;
                }
                User user = authService.register(cmd.username(), cmd.password());
                SessionService.IssuedSession issued = sessionService.issueSession(user.getId(), handler.getClientLabel());
                LOGGER.info("User registered: " + user.getUsername() + " from " + remoteAddr);
                handler.send(JsonCodec.okAuth(cmd.id(), user.getUsername(), issued.token(), issued.expiresAt()));
            }
            case Commands.LOGIN -> {
                long lockSeconds = rateLimiter.checkLoginLockoutSeconds(remoteAddr, cmd.username());
                if (lockSeconds > 0) {
                    LOGGER.warning("Login blocked by lockout for user '" + cmd.username() + "' from " + remoteAddr);
                    handler.send(JsonCodec.rateLimited(cmd.id(), lockSeconds,
                            "Too many failed login attempts. Try again in " + lockSeconds + "s."));
                    return true;
                }
                User user;
                try {
                    user = authService.authenticate(cmd.username(), cmd.password());
                } catch (ServiceException e) {
                    if (ErrorCodes.INVALID_CREDENTIALS.equals(e.getErrorCode())) {
                        long triggeredLock = rateLimiter.recordLoginFailure(remoteAddr, cmd.username());
                        LOGGER.warning("Failed login for user '" + cmd.username() + "' from " + remoteAddr);
                        if (triggeredLock > 0) {
                            LOGGER.warning("Login lockout triggered for user '" + cmd.username()
                                    + "' / address " + remoteAddr + " for " + triggeredLock + "s");
                            handler.send(JsonCodec.rateLimited(cmd.id(), triggeredLock,
                                    "Too many failed login attempts. Try again in " + triggeredLock + "s."));
                            return true;
                        }
                        handler.send(JsonCodec.error(cmd.id(), e.getErrorCode(), e.getMessage()));
                        return true;
                    }
                    throw e;
                }

                if (!sessionRegistry.register(user.getUsername(), handler)) {
                    LOGGER.warning("Rejected duplicate login for '" + user.getUsername() + "' from " + remoteAddr);
                    handler.send(JsonCodec.error(cmd.id(), ErrorCodes.ALREADY_LOGGED_IN, "User already logged in"));
                    return false;
                }
                SessionService.IssuedSession issued = sessionService.issueSession(user.getId(), handler.getClientLabel());
                handler.setAuthenticatedUser(user);
                handler.setSessionTokenHash(issued.tokenHash());
                rateLimiter.recordLoginSuccess(remoteAddr);
                connectionLimiter.markAuthenticated(remoteAddr);
                LOGGER.info("User logged in: " + user.getUsername() + " from " + remoteAddr);
                handler.send(JsonCodec.okAuth(cmd.id(), user.getUsername(), issued.token(), issued.expiresAt()));
                presenceService.broadcastOnline(user.getUsername());
                messageService.deliverUndeliveredMessages(user, handler);
            }
            case Commands.RESUME -> {
                long lockSeconds = rateLimiter.checkResumeLockoutSeconds(remoteAddr);
                if (lockSeconds > 0) {
                    LOGGER.warning("RESUME blocked by lockout from " + remoteAddr);
                    handler.send(JsonCodec.rateLimited(cmd.id(), lockSeconds,
                            "Too many invalid session resume attempts. Try again in " + lockSeconds + "s."));
                    return true;
                }
                SessionService.ResumeResult resumed;
                try {
                    resumed = sessionService.resumeSession(cmd.token());
                } catch (ServiceException e) {
                    long triggeredLock = rateLimiter.recordResumeFailure(remoteAddr);
                    LOGGER.warning("Invalid RESUME token from " + remoteAddr);
                    if (triggeredLock > 0) {
                        LOGGER.warning("RESUME lockout triggered for address " + remoteAddr + " for " + triggeredLock + "s");
                        handler.send(JsonCodec.rateLimited(cmd.id(), triggeredLock,
                                "Too many invalid session resume attempts. Try again in " + triggeredLock + "s."));
                        return true;
                    }
                    handler.send(JsonCodec.error(cmd.id(), ErrorCodes.INVALID_TOKEN, e.getMessage()));
                    return true;
                }

                User user = resumed.user();
                rateLimiter.recordResumeSuccess(remoteAddr);
                ClientHandler replaced = sessionRegistry.replace(user.getUsername(), handler);
                if (replaced != null && replaced != handler) {
                    replaced.close();
                }
                handler.setAuthenticatedUser(user);
                handler.setSessionTokenHash(resumed.tokenHash());
                connectionLimiter.markAuthenticated(remoteAddr);
                LOGGER.info("Session resumed for '" + user.getUsername() + "' from " + remoteAddr);
                handler.send(JsonCodec.okAuth(cmd.id(), user.getUsername(), null, resumed.expiresAt()));
                if (replaced == null) {
                    presenceService.broadcastOnline(user.getUsername());
                }
                messageService.deliverUndeliveredMessages(user, handler);
            }
            default -> {
                LOGGER.warning("Unauthenticated command " + cmd.type() + " from " + remoteAddr);
                handler.send(JsonCodec.error(cmd.id(), ErrorCodes.UNAUTHENTICATED, "Login required"));
            }
        }
        return true;
    }

    private boolean handleAuthenticated(ClientHandler handler, User user, ParsedCommand cmd, String remoteAddr)
            throws SQLException {
        switch (cmd.type()) {
            case Commands.LOGOUT -> {
                sessionService.revokeSession(handler.getSessionTokenHash());
                handler.send(JsonCodec.ok(cmd.id()));
                return false;
            }
            case Commands.USERS -> {
                List<String> online = presenceService.getOnlineUsersFor(user);
                handler.send(JsonCodec.okUsers(cmd.id(), "users", online,
                        presenceService.getLastSeenMapFor(user, online)));
            }
            case Commands.ALL_USERS -> {
                List<String> all = presenceService.getAllUsersExcept(user.getId());
                handler.send(JsonCodec.okUsers(cmd.id(), "users", all,
                        presenceService.getLastSeenMapFor(user, all)));
            }
            case Commands.GROUPS -> handler.send(JsonCodec.okGroups(cmd.id(), groupService.getUserGroupSummaries(user)));
            case Commands.SEND_MESSAGE -> {
                RateLimiter.MessageDecision decision = handler.tryConsumeMessageToken();
                if (!decision.allowed()) {
                    LOGGER.warning("Message rate limit exceeded for '" + user.getUsername() + "' from " + remoteAddr);
                    handler.send(JsonCodec.rateLimited(cmd.id(), decision.retryAfterSeconds(),
                            "You are sending messages too fast. Please slow down."));
                    return !decision.shouldClose();
                }
                String conv = cmd.conversation();
                Message saved;
                if (conv.startsWith(Commands.CONV_USER_PREFIX)) {
                    String recipient = conv.substring(Commands.CONV_USER_PREFIX.length());
                    saved = messageService.sendDirectMessage(
                            user, recipient, cmd.text(), cmd.clientMsgId(), cmd.replyTo(), cmd.attachmentId());
                } else {
                    String groupName = conv.substring(Commands.CONV_GROUP_PREFIX.length());
                    saved = groupService.sendGroupMessage(
                            user, groupName, cmd.text(), cmd.clientMsgId(), cmd.replyTo(), cmd.attachmentId());
                }
                handler.send(JsonCodec.okSendMessage(cmd.id(), saved.getId(), saved.getSentAt()));
            }
            case Commands.EDIT_MESSAGE -> {
                RateLimiter.MessageDecision decision = handler.tryConsumeMessageToken();
                if (!decision.allowed()) {
                    LOGGER.warning("Message rate limit exceeded for '" + user.getUsername() + "' from " + remoteAddr);
                    handler.send(JsonCodec.rateLimited(cmd.id(), decision.retryAfterSeconds(),
                            "You are sending requests too fast. Please slow down."));
                    return !decision.shouldClose();
                }
                messageService.editMessage(user, cmd.messageId(), cmd.text());
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.DELETE_MESSAGE -> {
                RateLimiter.MessageDecision decision = handler.tryConsumeMessageToken();
                if (!decision.allowed()) {
                    LOGGER.warning("Message rate limit exceeded for '" + user.getUsername() + "' from " + remoteAddr);
                    handler.send(JsonCodec.rateLimited(cmd.id(), decision.retryAfterSeconds(),
                            "You are sending requests too fast. Please slow down."));
                    return !decision.shouldClose();
                }
                messageService.deleteMessage(user, cmd.messageId());
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.MARK_DELIVERED -> {
                RateLimiter.MessageDecision decision = handler.tryConsumeReceiptToken();
                if (!decision.allowed()) {
                    handler.send(JsonCodec.rateLimited(cmd.id(), decision.retryAfterSeconds(),
                            "Too many receipt updates. Please slow down."));
                    return !decision.shouldClose();
                }
                messageService.markDelivered(user, cmd.messageIds());
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.MARK_READ -> {
                RateLimiter.MessageDecision decision = handler.tryConsumeReceiptToken();
                if (!decision.allowed()) {
                    handler.send(JsonCodec.rateLimited(cmd.id(), decision.retryAfterSeconds(),
                            "Too many receipt updates. Please slow down."));
                    return !decision.shouldClose();
                }
                messageService.markRead(user, cmd.conversation(), cmd.messageId());
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.SET_PRIVACY -> {
                if (userDao != null) {
                    userDao.updateSendReadReceipts(user.getId(), Boolean.TRUE.equals(cmd.flag()));
                }
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.TYPING -> {
                if (typingService != null) {
                    typingService.handleTyping(handler, user, cmd.conversation(), Boolean.TRUE.equals(cmd.flag()));
                }
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.REACT -> {
                RateLimiter.MessageDecision decision = handler.tryConsumeMessageToken();
                if (!decision.allowed()) {
                    LOGGER.warning("Reaction rate limit exceeded for '" + user.getUsername() + "' from " + remoteAddr);
                    handler.send(JsonCodec.rateLimited(cmd.id(), decision.retryAfterSeconds(),
                            "You are sending requests too fast. Please slow down."));
                    return !decision.shouldClose();
                }
                messageService.react(user, cmd.messageId(), cmd.emoji(), Boolean.TRUE.equals(cmd.flag()));
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.HISTORY -> {
                String conv = cmd.conversation();
                List<Message> history;
                if (conv.startsWith(Commands.CONV_USER_PREFIX)) {
                    String otherUser = conv.substring(Commands.CONV_USER_PREFIX.length());
                    history = messageService.getDirectHistory(user, otherUser, cmd.limit());
                } else {
                    String groupName = conv.substring(Commands.CONV_GROUP_PREFIX.length());
                    history = messageService.getGroupHistory(user, groupName, cmd.limit());
                }
                handler.send(JsonCodec.okHistory(cmd.id(), history));
            }
            case Commands.GROUP_CREATE -> {
                groupService.createGroup(user, cmd.groupName());
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.GROUP_JOIN -> {
                groupService.joinGroup(user, cmd.groupName());
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.GROUP_LEAVE -> {
                groupService.leaveGroup(user, cmd.groupName());
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.GROUP_SET_ROLE -> {
                groupService.setRole(user, cmd.groupName(), cmd.username(), cmd.client());
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.GROUP_ADD_MEMBER -> {
                groupService.addMember(user, cmd.groupName(), cmd.username());
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.GROUP_REMOVE_MEMBER -> {
                groupService.removeMember(user, cmd.groupName(), cmd.username());
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.GROUP_MEMBERS -> handler.send(
                    JsonCodec.okGroupMembers(cmd.id(), cmd.groupName(), groupService.getMembers(user, cmd.groupName())));
            case Commands.GROUP_INVITE_GET -> handler.send(
                    JsonCodec.okGroupInvite(cmd.id(), cmd.groupName(), groupService.getInviteCode(user, cmd.groupName())));
            case Commands.GROUP_INVITE_REGENERATE -> handler.send(
                    JsonCodec.okGroupInvite(cmd.id(), cmd.groupName(), groupService.regenerateInviteCode(user, cmd.groupName())));
            case Commands.GROUP_JOIN_BY_CODE -> {
                long retryAfter = rateLimiter.checkAndRecordInviteJoin(remoteAddr, handler);
                if (retryAfter > 0) {
                    LOGGER.warning("Invite join rate limit exceeded from " + remoteAddr);
                    handler.send(JsonCodec.rateLimited(cmd.id(), retryAfter,
                            "Too many invite code attempts. Please try again later."));
                    return true;
                }
                Group joined = groupService.joinByCode(user, cmd.token());
                handler.send(JsonCodec.okGroupJoined(cmd.id(), joined));
            }
            case Commands.GROUP_PIN -> {
                groupService.pinMessage(user, cmd.groupName(), cmd.messageId(), Boolean.TRUE.equals(cmd.flag()));
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.GROUP_PINS -> handler.send(
                    JsonCodec.okGroupPins(cmd.id(), cmd.groupName(), groupService.getPins(user, cmd.groupName())));
            case Commands.GROUP_MUTE -> {
                groupService.setMuted(user, cmd.groupName(), Boolean.TRUE.equals(cmd.flag()));
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.GROUP_UPDATE_INFO -> {
                Group updated = groupService.updateGroupInfo(user, cmd.groupName(), cmd.client(), cmd.text());
                handler.send(JsonCodec.okGroupJoined(cmd.id(), updated));
            }
            case Commands.BLOCK_USER -> {
                long retryAfter = rateLimiter.checkAndRecordBlock(user.getId());
                if (retryAfter > 0) {
                    handler.send(JsonCodec.rateLimited(cmd.id(), retryAfter, "Too many block requests. Slow down."));
                    return true;
                }
                blockService.blockUser(user, cmd.username());
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.UNBLOCK_USER -> {
                long retryAfter = rateLimiter.checkAndRecordBlock(user.getId());
                if (retryAfter > 0) {
                    handler.send(JsonCodec.rateLimited(cmd.id(), retryAfter, "Too many unblock requests. Slow down."));
                    return true;
                }
                blockService.unblockUser(user, cmd.username());
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.BLOCKED_LIST ->
                    handler.send(JsonCodec.okBlockedList(cmd.id(), blockService.getBlockedUsers(user)));
            case Commands.SEARCH_USERS -> {
                long retryAfter = rateLimiter.checkAndRecordSearch(user.getId());
                if (retryAfter > 0) {
                    handler.send(JsonCodec.rateLimited(cmd.id(), retryAfter, "Too many search requests. Slow down."));
                    return true;
                }
                handler.send(JsonCodec.okSearchUsers(
                        cmd.id(), accountService.searchUsers(user, cmd.text(), cmd.limit())));
            }
            case Commands.SEARCH_MESSAGES -> {
                long retryAfter = rateLimiter.checkAndRecordSearch(user.getId());
                if (retryAfter > 0) {
                    handler.send(JsonCodec.rateLimited(cmd.id(), retryAfter, "Too many search requests. Slow down."));
                    return true;
                }
                Instant from = com.surya.chat.protocol.ProtocolParser.parseOptionalInstantOrDate(
                        cmd.payload(), "from", false);
                Instant to = com.surya.chat.protocol.ProtocolParser.parseOptionalInstantOrDate(
                        cmd.payload(), "to", true);
                handler.send(JsonCodec.okSearchMessages(cmd.id(),
                        messageService.searchMessages(user, cmd.conversation(), cmd.text(), from, to, cmd.limit(), cmd.messageId())));
            }
            case Commands.SET_CONVERSATION_SETTINGS -> {
                JsonNode p = cmd.payload();
                Boolean muted = (p != null && p.has("muted") && !p.get("muted").isNull())
                        ? p.get("muted").asBoolean() : null;
                Boolean archived = (p != null && p.has("archived") && !p.get("archived").isNull())
                        ? p.get("archived").asBoolean() : null;
                var setting = accountService.setConversationSettings(user, cmd.conversation(), muted, archived);
                handler.send(JsonCodec.okConversationSettings(cmd.id(), setting));
            }
            case Commands.CONVERSATION_SETTINGS_LIST ->
                    handler.send(JsonCodec.okConversationSettingsList(cmd.id(), accountService.getConversationSettings(user)));
            case Commands.CHANGE_PASSWORD -> {
                accountService.changePassword(
                        user, remoteAddr, handler.getSessionTokenHash(), handler, cmd.password(), cmd.text());
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.LOGOUT_OTHER_SESSIONS -> {
                accountService.logoutOtherSessions(user, handler.getSessionTokenHash(), handler);
                handler.send(JsonCodec.ok(cmd.id()));
            }
            case Commands.SESSIONS_LIST ->
                    handler.send(JsonCodec.okSessionsList(
                            cmd.id(), accountService.listSessions(user, handler.getSessionTokenHash())));
            case Commands.GET_PROFILE ->
                    handler.send(JsonCodec.okProfile(cmd.id(), accountService.getProfile(user, cmd.username())));
            case Commands.UPDATE_PROFILE -> {
                boolean hasAvatarField = cmd.payload() != null && cmd.payload().has("avatarAttachmentId");
                handler.send(JsonCodec.okProfile(cmd.id(), accountService.updateProfile(
                        user, cmd.text(), cmd.client(), cmd.attachmentId(), hasAvatarField)));
            }
            case Commands.GET_PREFERENCES ->
                    handler.send(JsonCodec.okPreferences(
                            cmd.id(), accountService.getPreferencesUser(user), userDao.isSendReadReceipts(user.getId())));
            case Commands.SET_PREFERENCES -> {
                JsonNode p = cmd.payload();
                Boolean sound = p != null && p.has("soundEnabled") && !p.get("soundEnabled").isNull()
                        ? p.get("soundEnabled").asBoolean() : null;
                Boolean desktop = p != null && p.has("desktopNotifications") && !p.get("desktopNotifications").isNull()
                        ? p.get("desktopNotifications").asBoolean() : null;
                Boolean mentions = p != null && p.has("notifyMentionsOrDms") && !p.get("notifyMentionsOrDms").isNull()
                        ? p.get("notifyMentionsOrDms").asBoolean() : null;
                Boolean readReceipts = p != null && p.has("sendReadReceipts") && !p.get("sendReadReceipts").isNull()
                        ? p.get("sendReadReceipts").asBoolean() : null;
                Boolean unarchive = p != null && p.has("unarchiveOnMessage") && !p.get("unarchiveOnMessage").isNull()
                        ? p.get("unarchiveOnMessage").asBoolean() : null;
                User updated = accountService.updatePreferences(user, sound, desktop, mentions, readReceipts, unarchive);
                handler.send(JsonCodec.okPreferences(cmd.id(), updated, userDao.isSendReadReceipts(user.getId())));
            }
            default -> handler.send(JsonCodec.error(cmd.id(), ErrorCodes.BAD_REQUEST, "Unsupported command: " + cmd.type()));
        }
        return true;
    }
}
