package io.github.iy88.project2.statistics;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** Asia/Shanghai natural-day windows clipped to a half-open query window. */
final class DayBuckets {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    private DayBuckets() {
    }

    record Window(Instant from, Instant to) {
    }

    static Window clip(LocalDate day, Instant from, Instant to) {
        Instant start = day.atStartOfDay(BUSINESS_ZONE).toInstant();
        Instant end = day.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant();
        return new Window(start.isBefore(from) ? from : start, end.isAfter(to) ? to : end);
    }

    static LocalDate dateOf(Object value) {
        if (value instanceof LocalDate date) {
            return date;
        }
        if (value instanceof Instant instant) {
            return instant.atZone(BUSINESS_ZONE).toLocalDate();
        }
        if (value instanceof java.sql.Date date) {
            return date.toLocalDate();
        }
        return ((java.sql.Timestamp) value).toInstant().atZone(BUSINESS_ZONE).toLocalDate();
    }

    static LocalDate localDate(Instant instant) {
        return instant.atZone(BUSINESS_ZONE).toLocalDate();
    }

    static Instant startOfDay(LocalDate day) {
        return day.atStartOfDay(BUSINESS_ZONE).toInstant();
    }

    static Instant endOfDay(LocalDate day) {
        return day.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant();
    }
}
