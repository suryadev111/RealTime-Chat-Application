package com.surya.chat.protocol;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * Parses Protocol v2 JSON-line client requests and validates required fields and types.
 */
public final class ProtocolParser {

    private static final Validator DEFAULT_VALIDATOR = new Validator();

    private ProtocolParser() {
    }

    public record ParsedCommand(
            String id,
            String type,
            int protocol,
            String client,
            String username,
            String password,
            String token,
            String conversation,
            String text,
            String clientMsgId,
            Long replyTo,
            Long messageId,
            String groupName,
            int limit,
            List<Long> messageIds,
            String emoji,
            Boolean flag,
            String attachmentId,
            JsonNode payload
    ) {
        public ParsedCommand(
                String id, String type, int protocol, String client, String username, String password,
                String token, String conversation, String text, String clientMsgId,
                Long replyTo, Long messageId, String groupName, int limit) {
            this(id, type, protocol, client, username, password, token, conversation, text,
                    clientMsgId, replyTo, messageId, groupName, limit, null, null, null, null, null);
        }

        public ParsedCommand(
                String id, String type, int protocol, String client, String username, String password,
                String token, String conversation, String text, String clientMsgId,
                Long replyTo, Long messageId, String groupName, int limit,
                List<Long> messageIds, String emoji, Boolean flag) {
            this(id, type, protocol, client, username, password, token, conversation, text,
                    clientMsgId, replyTo, messageId, groupName, limit, messageIds, emoji, flag, null, null);
        }

        public ParsedCommand(
                String id, String type, int protocol, String client, String username, String password,
                String token, String conversation, String text, String clientMsgId,
                Long replyTo, Long messageId, String groupName, int limit,
                List<Long> messageIds, String emoji, Boolean flag, String attachmentId) {
            this(id, type, protocol, client, username, password, token, conversation, text,
                    clientMsgId, replyTo, messageId, groupName, limit, messageIds, emoji, flag, attachmentId, null);
        }

        public static ParsedCommand simple(String id, String type) {
            return new ParsedCommand(id, type, 0, null, null, null, null, null, null, null, null, null, null, 0);
        }
    }

    public static ParsedCommand parse(String line) throws ProtocolException {
        return parse(line, DEFAULT_VALIDATOR);
    }

    /**
     * Parses and validates a single UTF-8 JSON line using the supplied {@link Validator}.
     */
    public static ParsedCommand parse(String line, Validator validator) throws ProtocolException {
        if (line == null || line.isBlank()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Empty command");
        }
        if (line.getBytes(StandardCharsets.UTF_8).length > Commands.MAX_LINE_BYTES) {
            throw new ProtocolException(ErrorCodes.TOO_LONG, "Message exceeds 64 KB limit");
        }

        JsonNode root;
        try {
            root = JsonCodec.MAPPER.readTree(line);
        } catch (Exception e) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Invalid JSON");
        }
        if (root == null || !root.isObject()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "JSON request must be an object");
        }

        JsonNode idNode = root.get("id");
        String extractedId = (idNode != null && idNode.isTextual() && !idNode.asText().isBlank())
                ? idNode.asText()
                : null;

        try {
            String id = requireText(root, "id");
            if (id.isBlank()) {
                throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Missing request id");
            }
            String type = requireText(root, "type");
            if (type.isBlank()) {
                throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Missing request type");
            }

            return switch (type) {
                case Commands.HELLO -> parseHello(id, root);
                case Commands.REGISTER -> parseRegister(id, root, validator);
                case Commands.LOGIN -> parseLogin(id, root, validator);
                case Commands.RESUME -> parseResume(id, root);
                case Commands.LOGOUT, Commands.USERS, Commands.ALL_USERS, Commands.GROUPS, Commands.PING ->
                        ParsedCommand.simple(id, type);
                case Commands.SEND_MESSAGE -> parseSendMessage(id, root, validator);
                case Commands.EDIT_MESSAGE -> parseEditMessage(id, root, validator);
                case Commands.DELETE_MESSAGE -> parseDeleteMessage(id, root);
                case Commands.MARK_DELIVERED -> parseMarkDelivered(id, root, validator);
                case Commands.MARK_READ -> parseMarkRead(id, root, validator);
                case Commands.SET_PRIVACY -> parseSetPrivacy(id, root);
                case Commands.TYPING -> parseTyping(id, root, validator);
                case Commands.REACT -> parseReact(id, root, validator);
                case Commands.HISTORY -> parseHistory(id, root, validator);
                case Commands.GROUP_CREATE, Commands.GROUP_JOIN, Commands.GROUP_LEAVE ->
                        parseGroupAction(id, type, root, validator);
                case Commands.GROUP_SET_ROLE -> parseGroupSetRole(id, root, validator);
                case Commands.GROUP_ADD_MEMBER, Commands.GROUP_REMOVE_MEMBER -> parseGroupMemberAction(id, type, root, validator);
                case Commands.GROUP_MEMBERS, Commands.GROUP_INVITE_GET, Commands.GROUP_INVITE_REGENERATE, Commands.GROUP_PINS ->
                        parseGroupByField(id, type, root, validator);
                case Commands.GROUP_JOIN_BY_CODE -> parseGroupJoinByCode(id, root, validator);
                case Commands.GROUP_PIN -> parseGroupPin(id, root, validator);
                case Commands.GROUP_MUTE -> parseGroupMute(id, root, validator);
                case Commands.GROUP_UPDATE_INFO -> parseGroupUpdateInfo(id, root, validator);
                case Commands.BLOCK_USER, Commands.UNBLOCK_USER, Commands.GET_PROFILE ->
                        parseTargetUser(id, type, root, validator);
                case Commands.BLOCKED_LIST, Commands.CONVERSATION_SETTINGS_LIST,
                     Commands.LOGOUT_OTHER_SESSIONS, Commands.SESSIONS_LIST, Commands.GET_PREFERENCES ->
                        ParsedCommand.simple(id, type);
                case Commands.SEARCH_USERS -> parseSearchUsers(id, root, validator);
                case Commands.SEARCH_MESSAGES -> parseSearchMessages(id, root, validator);
                case Commands.SET_CONVERSATION_SETTINGS -> parseConversationSettings(id, root, validator);
                case Commands.CHANGE_PASSWORD -> parseChangePassword(id, root, validator);
                case Commands.UPDATE_PROFILE -> parseUpdateProfile(id, root, validator);
                case Commands.SET_PREFERENCES -> parseSetPreferences(id, root);
                default -> throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Unknown command: " + type);
            };
        } catch (ProtocolException e) {
            if (e.getRequestId() == null && extractedId != null) {
                throw new ProtocolException(e.getErrorCode(), e.getMessage(), extractedId);
            }
            throw e;
        }
    }

    private static ParsedCommand parseHello(String id, JsonNode root) throws ProtocolException {
        JsonNode protoNode = root.get("protocol");
        if (protoNode == null || !protoNode.isInt()) {
            throw new ProtocolException(ErrorCodes.UNSUPPORTED_PROTOCOL, "Missing or invalid protocol version");
        }
        int protocol = protoNode.asInt();
        String client = optionalText(root, "client");
        return new ParsedCommand(id, Commands.HELLO, protocol, client, null, null, null, null, null, null, null, null, null, 0);
    }

    private static ParsedCommand parseRegister(String id, JsonNode root, Validator validator) throws ProtocolException {
        String username = validator.validateUsername(requireText(root, "username"));
        String password = validator.validatePassword(requireText(root, "password"));
        return new ParsedCommand(id, Commands.REGISTER, 0, null, username, password, null, null, null, null, null, null, null, 0);
    }

    private static ParsedCommand parseLogin(String id, JsonNode root, Validator validator) throws ProtocolException {
        String username = validator.validateUsername(requireText(root, "username"));
        String password = requireText(root, "password");
        if (password.isEmpty() || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Invalid password length");
        }
        return new ParsedCommand(id, Commands.LOGIN, 0, null, username, password, null, null, null, null, null, null, null, 0);
    }

    private static ParsedCommand parseResume(String id, JsonNode root) throws ProtocolException {
        String token = requireText(root, "token");
        if (token.isBlank()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Missing field: token");
        }
        return new ParsedCommand(id, Commands.RESUME, 0, null, null, null, token, null, null, null, null, null, null, 0);
    }

    private static ParsedCommand parseSendMessage(String id, JsonNode root, Validator validator) throws ProtocolException {
        String conversation = validator.validateConversation(requireText(root, "conversation"));
        String attachmentId = optionalText(root, "attachmentId");
        String rawText = optionalText(root, "text");
        String text;
        if (attachmentId != null && !attachmentId.isBlank()) {
            if (rawText != null && !rawText.isEmpty()) {
                text = validator.validateMessageText(rawText);
            } else {
                text = "";
            }
        } else {
            text = validator.validateMessageText(requireText(root, "text"));
        }
        String clientMsgId = validator.validateClientMsgId(optionalText(root, "clientMsgId"));
        Long replyTo = optionalPositiveLong(root, "replyTo");
        return new ParsedCommand(id, Commands.SEND_MESSAGE, 0, null, null, null, null,
                conversation, text, clientMsgId, replyTo, null, null, 0, null, null, null,
                attachmentId != null && !attachmentId.isBlank() ? attachmentId.trim() : null);
    }

    private static ParsedCommand parseEditMessage(String id, JsonNode root, Validator validator) throws ProtocolException {
        long messageId = requirePositiveLong(root, "messageId");
        String text = validator.validateMessageText(requireText(root, "text"));
        return new ParsedCommand(id, Commands.EDIT_MESSAGE, 0, null, null, null, null, null, text, null, null, messageId, null, 0);
    }

    private static ParsedCommand parseDeleteMessage(String id, JsonNode root) throws ProtocolException {
        long messageId = requirePositiveLong(root, "messageId");
        return new ParsedCommand(id, Commands.DELETE_MESSAGE, 0, null, null, null, null, null, null, null, null, messageId, null, 0);
    }

    private static ParsedCommand parseHistory(String id, JsonNode root, Validator validator) throws ProtocolException {
        String conversation = validator.validateConversation(requireText(root, "conversation"));
        JsonNode limitNode = root.get("limit");
        if (limitNode == null || !limitNode.isInt()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "HISTORY limit must be an integer");
        }
        int limit = validator.validateHistoryLimit(limitNode.asInt());
        return new ParsedCommand(id, Commands.HISTORY, 0, null, null, null, null, conversation, null, null, null, null, null, limit);
    }

    private static ParsedCommand parseGroupAction(String id, String type, JsonNode root, Validator validator) throws ProtocolException {
        String name = validator.validateGroupName(requireText(root, "name"));
        return new ParsedCommand(id, type, 0, null, null, null, null, null, null, null, null, null, name, 0);
    }

    private static ParsedCommand parseMarkDelivered(String id, JsonNode root, Validator validator) throws ProtocolException {
        JsonNode arr = root.get("messageIds");
        if (arr == null || !arr.isArray()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Field 'messageIds' must be an array");
        }
        List<Long> ids = new ArrayList<>(arr.size());
        for (JsonNode n : arr) {
            if (!n.isIntegralNumber() || n.asLong() <= 0) {
                throw new ProtocolException(ErrorCodes.BAD_REQUEST, "messageIds must contain positive integers");
            }
            ids.add(n.asLong());
        }
        validator.validateMessageIdList(ids);
        return new ParsedCommand(id, Commands.MARK_DELIVERED, 0, null, null, null, null,
                null, null, null, null, null, null, 0, List.copyOf(ids), null, null);
    }

    private static ParsedCommand parseMarkRead(String id, JsonNode root, Validator validator) throws ProtocolException {
        String conversation = validator.validateConversation(requireText(root, "conversation"));
        long upToMessageId = requirePositiveLong(root, "upToMessageId");
        return new ParsedCommand(id, Commands.MARK_READ, 0, null, null, null, null,
                conversation, null, null, null, upToMessageId, null, 0, null, null, null);
    }

    private static ParsedCommand parseSetPrivacy(String id, JsonNode root) throws ProtocolException {
        boolean sendReadReceipts = requireBoolean(root, "sendReadReceipts");
        return new ParsedCommand(id, Commands.SET_PRIVACY, 0, null, null, null, null,
                null, null, null, null, null, null, 0, null, null, sendReadReceipts);
    }

    private static ParsedCommand parseTyping(String id, JsonNode root, Validator validator) throws ProtocolException {
        String conversation = validator.validateConversation(requireText(root, "conversation"));
        boolean typing = requireBoolean(root, "typing");
        return new ParsedCommand(id, Commands.TYPING, 0, null, null, null, null,
                conversation, null, null, null, null, null, 0, null, null, typing);
    }

    private static ParsedCommand parseReact(String id, JsonNode root, Validator validator) throws ProtocolException {
        long messageId = requirePositiveLong(root, "messageId");
        String emoji = validator.validateReactionEmoji(requireText(root, "emoji"));
        boolean on = requireBoolean(root, "on");
        return new ParsedCommand(id, Commands.REACT, 0, null, null, null, null,
                null, null, null, null, messageId, null, 0, null, emoji, on);
    }

    private static ParsedCommand parseGroupJoinByCode(String id, JsonNode root, Validator validator) throws ProtocolException {
        String code = validator.validateInviteCode(requireText(root, "code"));
        return new ParsedCommand(id, Commands.GROUP_JOIN_BY_CODE, 0, null, null, null, code,
                null, null, null, null, null, null, 0, null, null, null);
    }

    private static ParsedCommand parseGroupByField(String id, String type, JsonNode root, Validator validator) throws ProtocolException {
        String group = validator.validateGroupName(requireText(root, "group"));
        return new ParsedCommand(id, type, 0, null, null, null, null, null, null, null, null, null, group, 0);
    }

    private static ParsedCommand parseGroupMemberAction(String id, String type, JsonNode root, Validator validator) throws ProtocolException {
        String group = validator.validateGroupName(requireText(root, "group"));
        String user = validator.validateUsername(requireText(root, "user"));
        return new ParsedCommand(id, type, 0, null, user, null, null, null, null, null, null, null, group, 0);
    }

    private static ParsedCommand parseGroupSetRole(String id, JsonNode root, Validator validator) throws ProtocolException {
        String group = validator.validateGroupName(requireText(root, "group"));
        String user = validator.validateUsername(requireText(root, "user"));
        String role = validator.validateGroupRole(requireText(root, "role"));
        return new ParsedCommand(id, Commands.GROUP_SET_ROLE, 0, role, user, null, null, null, null, null, null, null, group, 0);
    }

    private static ParsedCommand parseGroupPin(String id, JsonNode root, Validator validator) throws ProtocolException {
        String group = validator.validateGroupName(requireText(root, "group"));
        long messageId = requirePositiveLong(root, "messageId");
        boolean on = requireBoolean(root, "on");
        return new ParsedCommand(id, Commands.GROUP_PIN, 0, null, null, null, null,
                null, null, null, null, messageId, group, 0, null, null, on);
    }

    private static ParsedCommand parseGroupMute(String id, JsonNode root, Validator validator) throws ProtocolException {
        String group = validator.validateGroupName(requireText(root, "group"));
        boolean muted = requireBoolean(root, "muted");
        return new ParsedCommand(id, Commands.GROUP_MUTE, 0, null, null, null, null,
                null, null, null, null, null, group, 0, null, null, muted);
    }

    private static ParsedCommand parseGroupUpdateInfo(String id, JsonNode root, Validator validator) throws ProtocolException {
        String group = validator.validateGroupName(requireText(root, "group"));
        String newNameRaw = optionalText(root, "name");
        String newName = newNameRaw != null ? validator.validateGroupName(newNameRaw) : null;
        String descRaw = optionalText(root, "description");
        String desc = descRaw != null ? validator.validateGroupDescription(descRaw) : null;
        if (newName == null && desc == null) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "At least one of name or description is required");
        }
        return new ParsedCommand(id, Commands.GROUP_UPDATE_INFO, 0, newName, null, null, null,
                null, desc, null, null, null, group, 0);
    }

    private static boolean requireBoolean(JsonNode root, String field) throws ProtocolException {
        JsonNode node = root.get(field);
        if (node == null || node.isNull() || !node.isBoolean()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Field '" + field + "' must be a boolean");
        }
        return node.asBoolean();
    }

    private static long requirePositiveLong(JsonNode root, String field) throws ProtocolException {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Missing field: " + field);
        }
        if (!node.isIntegralNumber() || node.asLong() <= 0) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Field '" + field + "' must be a positive integer");
        }
        return node.asLong();
    }

    private static Long optionalPositiveLong(JsonNode root, String field) throws ProtocolException {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isIntegralNumber() || node.asLong() <= 0) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Field '" + field + "' must be a positive integer");
        }
        return node.asLong();
    }

    private static String requireText(JsonNode root, String field) throws ProtocolException {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Missing field: " + field);
        }
        if (!node.isTextual()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Field '" + field + "' must be a string");
        }
        return node.asText();
    }

    private static ParsedCommand parseTargetUser(String id, String type, JsonNode root, Validator validator)
            throws ProtocolException {
        String user = validator.validateUsername(requireText(root, "user"));
        return new ParsedCommand(id, type, 0, null, user, null, null, null, null, null, null, null, null, 0);
    }

    private static ParsedCommand parseSearchUsers(String id, JsonNode root, Validator validator)
            throws ProtocolException {
        String query = validator.validateSearchQuery(requireText(root, "query"));
        int limit = 20;
        JsonNode limitNode = root.get("limit");
        if (limitNode != null && !limitNode.isNull()) {
            if (!limitNode.isInt() || limitNode.asInt() < 1 || limitNode.asInt() > 20) {
                throw new ProtocolException(ErrorCodes.BAD_REQUEST, "limit must be between 1 and 20");
            }
            limit = limitNode.asInt();
        }
        return new ParsedCommand(id, Commands.SEARCH_USERS, 0, null, null, null, null,
                null, query, null, null, null, null, limit);
    }

    private static ParsedCommand parseSearchMessages(String id, JsonNode root, Validator validator)
            throws ProtocolException {
        String rawConv = optionalText(root, "conversation");
        String conversation = (rawConv != null && !rawConv.isBlank())
                ? validator.validateConversation(rawConv)
                : null;
        String query = validator.validateSearchQuery(requireText(root, "query"));
        int limit = 20;
        JsonNode limitNode = root.get("limit");
        if (limitNode != null && !limitNode.isNull()) {
            if (!limitNode.isInt() || limitNode.asInt() < 1 || limitNode.asInt() > 50) {
                throw new ProtocolException(ErrorCodes.BAD_REQUEST, "limit must be between 1 and 50");
            }
            limit = limitNode.asInt();
        }
        Long before = optionalPositiveLong(root, "before");
        // Validate optional from/to timestamps/dates if supplied
        validateOptionalInstantOrDate(root, "from");
        validateOptionalInstantOrDate(root, "to");
        return new ParsedCommand(id, Commands.SEARCH_MESSAGES, 0, null, null, null, null,
                conversation, query, null, null, before, null, limit, null, null, null, null, root);
    }

    private static ParsedCommand parseConversationSettings(String id, JsonNode root, Validator validator)
            throws ProtocolException {
        String conversation = validator.validateConversation(requireText(root, "conversation"));
        if ((root.get("muted") == null || root.get("muted").isNull())
                && (root.get("archived") == null || root.get("archived").isNull())) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "At least one of 'muted' or 'archived' is required");
        }
        if (root.has("muted") && !root.get("muted").isNull() && !root.get("muted").isBoolean()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Field 'muted' must be a boolean");
        }
        if (root.has("archived") && !root.get("archived").isNull() && !root.get("archived").isBoolean()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Field 'archived' must be a boolean");
        }
        return new ParsedCommand(id, Commands.SET_CONVERSATION_SETTINGS, 0, null, null, null, null,
                conversation, null, null, null, null, null, 0, null, null, null, null, root);
    }

    private static ParsedCommand parseChangePassword(String id, JsonNode root, Validator validator)
            throws ProtocolException {
        String oldPassword = requireText(root, "oldPassword");
        if (oldPassword.isEmpty() || oldPassword.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Invalid password length");
        }
        String newPassword = validator.validateNewPassword(requireText(root, "newPassword"));
        return new ParsedCommand(id, Commands.CHANGE_PASSWORD, 0, null, null, oldPassword, null,
                null, newPassword, null, null, null, null, 0);
    }

    private static ParsedCommand parseUpdateProfile(String id, JsonNode root, Validator validator)
            throws ProtocolException {
        String displayName = optionalText(root, "displayName");
        if (displayName != null) {
            displayName = validator.validateDisplayName(displayName);
        }
        String bio = optionalText(root, "bio");
        if (bio != null) {
            bio = validator.validateBio(bio);
        }
        String avatarId = optionalText(root, "avatarAttachmentId");
        return new ParsedCommand(id, Commands.UPDATE_PROFILE, 0, bio, null, null, null,
                null, displayName, null, null, null, null, 0, null, null, null, avatarId, root);
    }

    private static ParsedCommand parseSetPreferences(String id, JsonNode root) throws ProtocolException {
        for (String field : List.of("soundEnabled", "desktopNotifications", "notifyMentionsOrDms",
                "sendReadReceipts", "unarchiveOnMessage")) {
            JsonNode n = root.get(field);
            if (n != null && !n.isNull() && !n.isBoolean()) {
                throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Field '" + field + "' must be a boolean");
            }
        }
        return new ParsedCommand(id, Commands.SET_PREFERENCES, 0, null, null, null, null,
                null, null, null, null, null, null, 0, null, null, null, null, root);
    }

    public static Instant parseOptionalInstantOrDate(JsonNode root, String field, boolean endOfDay) {
        if (root == null) {
            return null;
        }
        JsonNode node = root.get(field);
        if (node == null || node.isNull() || !node.isTextual() || node.asText().isBlank()) {
            return null;
        }
        String text = node.asText().trim();
        try {
            return Instant.parse(text);
        } catch (Exception ignored) {
            LocalDate d = LocalDate.parse(text);
            return endOfDay
                    ? d.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().minusNanos(1)
                    : d.atStartOfDay(ZoneOffset.UTC).toInstant();
        }
    }

    private static void validateOptionalInstantOrDate(JsonNode root, String field) throws ProtocolException {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return;
        }
        if (!node.isTextual()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Field '" + field + "' must be an ISO-8601 date or timestamp");
        }
        if (node.asText().isBlank()) {
            return;
        }
        try {
            parseOptionalInstantOrDate(root, field, false);
        } catch (Exception e) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Invalid date/timestamp for '" + field + "'");
        }
    }

    private static String optionalText(JsonNode root, String field) throws ProtocolException {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Field '" + field + "' must be a string");
        }
        return node.asText();
    }
}
