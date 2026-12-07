package com.surya.chat.client.util;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Formats UTC {@link Instant} timestamps into local display strings and day labels.
 */
public final class TimeFormat {

    private static final ZoneId LOCAL_ZONE = ZoneId.systemDefault();
    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("HH:mm").withZone(LOCAL_ZONE);
    private static final DateTimeFormatter DATE_FORMATTER =
            DateTimeFormatter.ofPattern("MMM d, yyyy").withZone(LOCAL_ZONE);

    private TimeFormat() {
    }

    public static String formatMessageTime(Instant instant) {
        if (instant == null) {
            return "";
        }
        return TIME_FORMATTER.format(instant);
    }

    public static LocalDate toLocalDate(Instant instant) {
        return (instant != null ? instant : Instant.now()).atZone(LOCAL_ZONE).toLocalDate();
    }

    public static String formatDayLabel(Instant instant) {
        LocalDate date = toLocalDate(instant);
        LocalDate today = LocalDate.now(LOCAL_ZONE);
        if (date.equals(today)) {
            return "Today";
        }
        if (date.equals(today.minusDays(1))) {
            return "Yesterday";
        }
        return DATE_FORMATTER.format(instant);
    }
}
