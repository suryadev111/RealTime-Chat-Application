package com.surya.chat.client.net;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * Parses raw server-to-client protocol lines into typed {@link ServerMessage} instances,
 * matching the exact formats defined in the server's {@code Commands.java}.
 */
public final class ServerMessageParser {

    private static final String DELIMITER = "|";
    private static final String DELIMITER_REGEX = "\\|";

    private static final String OK = "OK";
    private static final String ERROR = "ERROR";
    private static final String MSG = "MSG";
    private static final String GROUP_MSG = "GROUP_MSG";
    private static final String STATUS = "STATUS";
    private static final String USERS = "USERS";
    private static final String ALL_USERS = "ALL_USERS";
    private static final String GROUPS = "GROUPS";
    private static final String HISTORY = "HISTORY";
    private static final String ONLINE = "ONLINE";
    private static final String OFFLINE = "OFFLINE";

    private ServerMessageParser() {
    }

    public static ServerMessage parse(String line) {
        if (line == null || line.isBlank()) {
            throw new IllegalArgumentException("Empty server line");
        }

        String cleaned = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
        int firstPipe = cleaned.indexOf(DELIMITER);
        String command = firstPipe == -1 ? cleaned : cleaned.substring(0, firstPipe);

        return switch (command) {
            case OK -> parseOk(cleaned);
            case ERROR -> parseError(cleaned);
            case MSG -> parseDirectMessage(cleaned);
            case GROUP_MSG -> parseGroupMessage(cleaned);
            case STATUS -> parseStatus(cleaned);
            case USERS -> parseUsers(cleaned);
            case ALL_USERS -> parseAllUsers(cleaned);
            case GROUPS -> parseGroups(cleaned);
            case HISTORY -> parseHistory(cleaned);
            default -> throw new IllegalArgumentException("Unknown server message type: " + command);
        };
    }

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

    private static ServerMessage.Ok parseOk(String line) {
        String[] parts = line.split(DELIMITER_REGEX, 2);
        if (parts.length != 2) {
            throw new IllegalArgumentException("Malformed OK line: " + line);
        }
        return new ServerMessage.Ok(parts[1]);
    }

    private static ServerMessage.Error parseError(String line) {
        String[] parts = line.split(DELIMITER_REGEX, 2);
        if (parts.length != 2 || parts[1].isBlank()) {
            throw new IllegalArgumentException("Malformed ERROR line: " + line);
        }
        return new ServerMessage.Error(parts[1]);
    }

    private static ServerMessage.DirectMessage parseDirectMessage(String line) {
        TimestampSplit split = splitTrailingTimestamp(line, MSG);
        String[] parts = split.prefix().split(DELIMITER_REGEX, 3);
        if (parts.length != 3 || parts[1].isBlank()) {
            throw new IllegalArgumentException("Malformed MSG line: " + line);
        }
        return new ServerMessage.DirectMessage(parts[1], unescapeText(parts[2]), split.timestamp());
    }

    private static ServerMessage.GroupMessage parseGroupMessage(String line) {
        TimestampSplit split = splitTrailingTimestamp(line, GROUP_MSG);
        String[] parts = split.prefix().split(DELIMITER_REGEX, 4);
        if (parts.length != 4 || parts[1].isBlank() || parts[2].isBlank()) {
            throw new IllegalArgumentException("Malformed GROUP_MSG line: " + line);
        }
        return new ServerMessage.GroupMessage(parts[1], parts[2], unescapeText(parts[3]), split.timestamp());
    }

    private static ServerMessage.History parseHistory(String line) {
        TimestampSplit split = splitTrailingTimestamp(line, HISTORY);
        String[] parts = split.prefix().split(DELIMITER_REGEX, 3);
        if (parts.length != 3 || parts[1].isBlank()) {
            throw new IllegalArgumentException("Malformed HISTORY line: " + line);
        }
        return new ServerMessage.History(parts[1], unescapeText(parts[2]), split.timestamp());
    }

    private static ServerMessage.Status parseStatus(String line) {
        String[] parts = line.split(DELIMITER_REGEX, -1);
        if (parts.length != 3 || parts[1].isBlank()) {
            throw new IllegalArgumentException("Malformed STATUS line: " + line);
        }
        boolean online = switch (parts[2]) {
            case ONLINE -> true;
            case OFFLINE -> false;
            default -> throw new IllegalArgumentException("Invalid STATUS state: " + parts[2]);
        };
        return new ServerMessage.Status(parts[1], online);
    }

    private static ServerMessage.Users parseUsers(String line) {
        return new ServerMessage.Users(parseCommaList(line, USERS));
    }

    private static ServerMessage.AllUsers parseAllUsers(String line) {
        return new ServerMessage.AllUsers(parseCommaList(line, ALL_USERS));
    }

    private static ServerMessage.Groups parseGroups(String line) {
        return new ServerMessage.Groups(parseCommaList(line, GROUPS));
    }

    private static List<String> parseCommaList(String line, String command) {
        String[] parts = line.split(DELIMITER_REGEX, 2);
        if (parts.length != 2) {
            throw new IllegalArgumentException("Malformed " + command + " line: " + line);
        }
        List<String> items = new ArrayList<>();
        if (!parts[1].isBlank()) {
            for (String token : parts[1].split(",")) {
                String trimmed = token.trim();
                if (!trimmed.isEmpty()) {
                    items.add(trimmed);
                }
            }
        }
        return List.copyOf(items);
    }

    private record TimestampSplit(String prefix, Instant timestamp) {
    }

    private static TimestampSplit splitTrailingTimestamp(String line, String command) {
        int lastPipe = line.lastIndexOf(DELIMITER);
        if (lastPipe <= command.length()) {
            throw new IllegalArgumentException("Missing timestamp in " + command + " line: " + line);
        }
        String prefix = line.substring(0, lastPipe);
        String rawTimestamp = line.substring(lastPipe + 1).trim();
        try {
            return new TimestampSplit(prefix, Instant.parse(rawTimestamp));
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid timestamp in " + command + " line: " + rawTimestamp, e);
        }
    }
}
