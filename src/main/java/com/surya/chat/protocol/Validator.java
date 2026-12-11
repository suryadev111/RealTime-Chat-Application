package com.surya.chat.protocol;

import com.surya.chat.util.Config;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Validates all user-supplied Protocol v2 fields against configured limits.
 */
public final class Validator {

    public static final Set<String> DEFAULT_ALLOWED_REACTIONS = Set.of(
            "\uD83D\uDC4D", // 👍
            "\u2764\uFE0F", // ❤️
            "\uD83D\uDE02", // 😂
            "\uD83D\uDE2E", // 😮
            "\uD83D\uDE22", // 😢
            "\uD83D\uDE4F"  // 🙏
    );

    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9_.-]+$");
    private static final Pattern GROUP_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9_ .-]+$");

    private final int usernameMin;
    private final int usernameMax;
    private final int passwordMin;
    private final int passwordMaxBytes;
    private final int groupNameMin;
    private final int groupNameMax;
    private final int messageMax;
    private final int historyMax;
    private final Set<String> allowedReactions;

    public Validator() {
        this(3, 30, 8, 72, 3, 50, 4000, 200, DEFAULT_ALLOWED_REACTIONS);
    }

    public Validator(Config config) {
        this(
                config.getUsernameMinLength(),
                config.getUsernameMaxLength(),
                config.getPasswordMinLength(),
                config.getPasswordMaxBytes(),
                config.getGroupNameMinLength(),
                config.getGroupNameMaxLength(),
                config.getMessageMaxLength(),
                config.getHistoryMaxLimit(),
                DEFAULT_ALLOWED_REACTIONS
        );
    }

    public Validator(
            int usernameMin,
            int usernameMax,
            int passwordMin,
            int passwordMaxBytes,
            int groupNameMin,
            int groupNameMax,
            int messageMax,
            int historyMax) {
        this(usernameMin, usernameMax, passwordMin, passwordMaxBytes, groupNameMin, groupNameMax, messageMax, historyMax, DEFAULT_ALLOWED_REACTIONS);
    }

    public Validator(
            int usernameMin,
            int usernameMax,
            int passwordMin,
            int passwordMaxBytes,
            int groupNameMin,
            int groupNameMax,
            int messageMax,
            int historyMax,
            Set<String> allowedReactions) {
        this.usernameMin = usernameMin;
        this.usernameMax = usernameMax;
        this.passwordMin = passwordMin;
        this.passwordMaxBytes = passwordMaxBytes;
        this.groupNameMin = groupNameMin;
        this.groupNameMax = groupNameMax;
        this.messageMax = messageMax;
        this.historyMax = historyMax;
        this.allowedReactions = allowedReactions != null && !allowedReactions.isEmpty()
                ? Set.copyOf(allowedReactions)
                : DEFAULT_ALLOWED_REACTIONS;
    }

    public String validateUsername(String username) throws ProtocolException {
        if (username == null || username.length() < usernameMin || username.length() > usernameMax
                || !USERNAME_PATTERN.matcher(username).matches()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST,
                    "Username must be " + usernameMin + " to " + usernameMax
                            + " characters using letters, digits, dot, dash or underscore");
        }
        return username;
    }

    public String validatePassword(String password) throws ProtocolException {
        if (password == null || password.length() < passwordMin || password.length() > passwordMaxBytes) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST,
                    "Password must be " + passwordMin + " to " + passwordMaxBytes + " characters");
        }
        int utf8Bytes = password.getBytes(StandardCharsets.UTF_8).length;
        if (utf8Bytes > passwordMaxBytes) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST,
                    "Password exceeds " + passwordMaxBytes + " UTF-8 bytes");
        }
        return password;
    }

    public String validateGroupName(String groupName) throws ProtocolException {
        if (groupName == null || groupName.isBlank()
                || groupName.length() < groupNameMin || groupName.length() > groupNameMax
                || !GROUP_NAME_PATTERN.matcher(groupName).matches()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST,
                    "Group name must be " + groupNameMin + "-" + groupNameMax + " characters from [A-Za-z0-9_ .-]");
        }
        return groupName;
    }

    public String validateConversation(String conversation) throws ProtocolException {
        if (conversation == null || conversation.isEmpty()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Conversation is required");
        }
        if (conversation.startsWith(Commands.CONV_USER_PREFIX)) {
            validateUsername(conversation.substring(Commands.CONV_USER_PREFIX.length()));
            return conversation;
        }
        if (conversation.startsWith(Commands.CONV_GROUP_PREFIX)) {
            validateGroupName(conversation.substring(Commands.CONV_GROUP_PREFIX.length()));
            return conversation;
        }
        throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Conversation must start with user: or group:");
    }

    public String validateMessageText(String text) throws ProtocolException {
        if (text == null) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Message text is required");
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Message text cannot be blank");
        }
        if (trimmed.length() > messageMax) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST,
                    "Message text exceeds " + messageMax + " characters");
        }
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (Character.isISOControl(cp) && cp != '\n' && cp != '\t') {
                throw new ProtocolException(ErrorCodes.BAD_REQUEST,
                        "Message text contains disallowed control characters");
            }
            i += Character.charCount(cp);
        }
        return trimmed;
    }

    public int validateHistoryLimit(int limit) throws ProtocolException {
        if (limit < 1 || limit > historyMax) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST,
                    "HISTORY limit must be between 1 and " + historyMax);
        }
        return limit;
    }

    public String validateSearchQuery(String query) throws ProtocolException {
        if (query == null) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Search query is required");
        }
        String trimmed = query.trim();
        if (trimmed.length() < 2) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Search query must be at least 2 characters");
        }
        if (trimmed.length() > 100) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Search query must not exceed 100 characters");
        }
        rejectControlChars(trimmed, false, "Search query");
        return trimmed;
    }

    public String validateDisplayName(String displayName) throws ProtocolException {
        if (displayName == null) {
            return null;
        }
        String trimmed = displayName.trim();
        if (trimmed.length() > 60) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Display name must not exceed 60 characters");
        }
        rejectControlChars(trimmed, false, "Display name");
        return trimmed;
    }

    public String validateBio(String bio) throws ProtocolException {
        if (bio == null) {
            return null;
        }
        String trimmed = bio.trim();
        if (trimmed.length() > 280) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Bio must not exceed 280 characters");
        }
        rejectControlChars(trimmed, true, "Bio");
        return trimmed;
    }

    public String validateNewPassword(String password) throws ProtocolException {
        if (password == null || password.length() < passwordMin) {
            throw new ProtocolException(ErrorCodes.WEAK_PASSWORD,
                    "Password must be at least " + passwordMin + " characters");
        }
        int utf8Bytes = password.getBytes(StandardCharsets.UTF_8).length;
        if (utf8Bytes > passwordMaxBytes) {
            throw new ProtocolException(ErrorCodes.WEAK_PASSWORD,
                    "Password must not exceed " + passwordMaxBytes + " UTF-8 bytes");
        }
        return password;
    }

    private static void rejectControlChars(String s, boolean allowNewline, String label) throws ProtocolException {
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (Character.isISOControl(cp) && !(allowNewline && (cp == '\n' || cp == '\r' || cp == '\t'))) {
                throw new ProtocolException(ErrorCodes.BAD_REQUEST,
                        label + " contains disallowed control characters");
            }
            i += Character.charCount(cp);
        }
    }

    public String validateClientMsgId(String clientMsgId) throws ProtocolException {
        if (clientMsgId == null) {
            return null;
        }
        if (clientMsgId.length() != 36) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "clientMsgId must be a valid UUID");
        }
        try {
            UUID.fromString(clientMsgId);
        } catch (IllegalArgumentException e) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "clientMsgId must be a valid UUID");
        }
        return clientMsgId;
    }

    public String validateReactionEmoji(String emoji) throws ProtocolException {
        if (emoji == null || !allowedReactions.contains(emoji)) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Unsupported reaction emoji");
        }
        return emoji;
    }

    public List<Long> validateMessageIdList(List<Long> ids) throws ProtocolException {
        if (ids == null || ids.isEmpty() || ids.size() > 100) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "messageIds must contain 1 to 100 message IDs");
        }
        for (Long id : ids) {
            if (id == null || id <= 0) {
                throw new ProtocolException(ErrorCodes.BAD_REQUEST, "messageIds must contain positive integers");
            }
        }
        return ids;
    }

    public String validateGroupRole(String role) throws ProtocolException {
        if (!"ADMIN".equals(role) && !"MEMBER".equals(role)) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Role must be ADMIN or MEMBER");
        }
        return role;
    }

    public String validateGroupDescription(String description) throws ProtocolException {
        if (description == null) {
            return null;
        }
        String trimmed = description.trim();
        if (trimmed.length() > 280) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Group description cannot exceed 280 characters");
        }
        for (int i = 0; i < trimmed.length(); ) {
            int cp = trimmed.codePointAt(i);
            if (Character.isISOControl(cp) && cp != '\n' && cp != '\t') {
                throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Description contains disallowed control characters");
            }
            i += Character.charCount(cp);
        }
        return trimmed;
    }

    public String validateInviteCode(String code) throws ProtocolException {
        if (code == null) {
            throw new ProtocolException(ErrorCodes.BAD_REQUEST, "Invite code is required");
        }
        String trimmed = code.trim();
        if (trimmed.length() < 10 || trimmed.length() > 32) {
            throw new ProtocolException(ErrorCodes.INVALID_CODE, "Invalid invite code");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (!Character.isLetterOrDigit(c)) {
                throw new ProtocolException(ErrorCodes.INVALID_CODE, "Invalid invite code");
            }
        }
        return trimmed;
    }
}
