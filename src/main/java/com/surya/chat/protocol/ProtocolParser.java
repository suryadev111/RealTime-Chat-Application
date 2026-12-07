package com.surya.chat.protocol;

import java.util.Arrays;

/**
 * Parses raw line-based protocol commands into structured command + arguments,
 * preserving '|' inside message text via field-limited splitting.
 */
public final class ProtocolParser {

    private static final int MAX_HISTORY_LIMIT = 100;

    private ProtocolParser() {
    }

    public record ParsedCommand(String command, String[] args) {
        @Override
        public String toString() {
            return "ParsedCommand[command=" + command + ", args=" + Arrays.toString(args) + "]";
        }
    }

    /**
     * Parses a single line from a client into a validated {@link ParsedCommand}.
     */
    public static ParsedCommand parse(String line) throws ProtocolException {
        if (line == null || line.isBlank()) {
            throw new ProtocolException("Empty command");
        }

        String trimmed = stripTrailingCr(line);
        int firstDelim = trimmed.indexOf(Commands.DELIMITER);
        String command = (firstDelim == -1 ? trimmed : trimmed.substring(0, firstDelim)).trim();

        return switch (command) {
            case Commands.REGISTER -> parseExact(trimmed, Commands.REGISTER, 3, true);
            case Commands.LOGIN -> parseExact(trimmed, Commands.LOGIN, 3, true);
            case Commands.MSG -> parseTextCommand(trimmed, Commands.MSG);
            case Commands.GROUP_CREATE -> parseExact(trimmed, Commands.GROUP_CREATE, 2, true);
            case Commands.GROUP_JOIN -> parseExact(trimmed, Commands.GROUP_JOIN, 2, true);
            case Commands.GROUP_LEAVE -> parseExact(trimmed, Commands.GROUP_LEAVE, 2, true);
            case Commands.GROUP_MSG -> parseTextCommand(trimmed, Commands.GROUP_MSG);
            case Commands.HISTORY -> parseHistory(trimmed);
            case Commands.USERS -> parseNoArgs(trimmed, Commands.USERS);
            case Commands.ALL_USERS -> parseNoArgs(trimmed, Commands.ALL_USERS);
            case Commands.GROUPS -> parseNoArgs(trimmed, Commands.GROUPS);
            case Commands.LOGOUT -> parseNoArgs(trimmed, Commands.LOGOUT);
            default -> throw new ProtocolException("Unknown command: " + command);
        };
    }

    /**
     * Escapes backslashes and newlines before sending over the line-based wire protocol.
     */
    public static String escapeText(String text) {
        if (text == null) {
            return "";
        }
        return text
                .replace("\\", "\\\\")
                .replace("\r\n", "\\n")
                .replace("\n", "\\n")
                .replace("\r", "\\n");
    }

    /**
     * Restores escaped newlines and backslashes received from the wire protocol.
     */
    public static String unescapeText(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length()) {
                char next = text.charAt(i + 1);
                if (next == 'n') {
                    sb.append('\n');
                    i++;
                    continue;
                } else if (next == '\\') {
                    sb.append('\\');
                    i++;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static ParsedCommand parseNoArgs(String line, String command) throws ProtocolException {
        if (!line.equals(command)) {
            throw new ProtocolException(command + " takes no arguments");
        }
        return new ParsedCommand(command, new String[0]);
    }

    private static ParsedCommand parseExact(String line, String command, int expectedParts, boolean validateFirstArgIdentifier)
            throws ProtocolException {
        String[] parts = line.split(Commands.DELIMITER_REGEX, -1);
        if (parts.length != expectedParts) {
            throw new ProtocolException("Invalid format for " + command);
        }
        for (int i = 1; i < parts.length; i++) {
            if (parts[i].isBlank()) {
                throw new ProtocolException("Missing argument for " + command);
            }
        }
        if (validateFirstArgIdentifier) {
            validateIdentifier(parts[1], command);
        }
        return new ParsedCommand(command, Arrays.copyOfRange(parts, 1, parts.length));
    }

    private static ParsedCommand parseTextCommand(String line, String command) throws ProtocolException {
        // Limit 3 preserves '|' characters inside the message text
        String[] parts = line.split(Commands.DELIMITER_REGEX, 3);
        if (parts.length != 3 || parts[1].isBlank() || parts[2].isEmpty()) {
            throw new ProtocolException("Invalid format for " + command);
        }
        validateIdentifier(parts[1], command);
        String text = unescapeText(parts[2]);
        return new ParsedCommand(command, new String[]{parts[1], text});
    }

    private static ParsedCommand parseHistory(String line) throws ProtocolException {
        String[] parts = line.split(Commands.DELIMITER_REGEX, -1);
        if (parts.length != 3 || parts[1].isBlank() || parts[2].isBlank()) {
            throw new ProtocolException("Invalid format for HISTORY. Expected HISTORY|target|limit");
        }
        validateIdentifier(parts[1], Commands.HISTORY);
        int limit;
        try {
            limit = Integer.parseInt(parts[2].trim());
        } catch (NumberFormatException e) {
            throw new ProtocolException("HISTORY limit must be an integer");
        }
        if (limit <= 0 || limit > MAX_HISTORY_LIMIT) {
            throw new ProtocolException("HISTORY limit must be between 1 and " + MAX_HISTORY_LIMIT);
        }
        return new ParsedCommand(Commands.HISTORY, new String[]{parts[1], String.valueOf(limit)});
    }

    private static void validateIdentifier(String value, String command) throws ProtocolException {
        if (value.contains(",") || value.chars().anyMatch(Character::isWhitespace)) {
            throw new ProtocolException("Invalid identifier in " + command + ": spaces and commas are not allowed");
        }
    }

    private static String stripTrailingCr(String line) {
        return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
    }
}
