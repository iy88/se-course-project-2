package io.github.iy88.project2.core.time;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** A rolling 24-hour window uses 24 equal intervals anchored at the lower bound.
 * Longer periods retain clipped Asia/Shanghai calendar days. */
public record TrendBucket(Instant from, Instant to) implements Comparable<TrendBucket> {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public static boolean hourly(Instant from, Instant to) {
        return Duration.between(from, to).equals(Duration.ofHours(24));
    }

    /** An hour index is relative to the unrounded window start. Daily queries return a SQL date. */
    public static TrendBucket of(Object key, Instant from, Instant to) {
        if (key instanceof Number index) {
            Instant start = from.plusSeconds(index.longValue() * 3600);
            return new TrendBucket(start, start.plusSeconds(3600));
        }
        LocalDate day = switch (key) {
            case LocalDate date -> date;
            case java.sql.Date date -> date.toLocalDate();
            case Instant instant -> instant.atZone(ZONE).toLocalDate();
            case java.sql.Timestamp stamp -> stamp.toInstant().atZone(ZONE).toLocalDate();
            default -> throw new IllegalArgumentException("Invalid trend bucket");
        };
        Instant start = day.atStartOfDay(ZONE).toInstant();
        Instant end = day.plusDays(1).atStartOfDay(ZONE).toInstant();
        return new TrendBucket(start.isBefore(from) ? from : start, end.isAfter(to) ? to : end);
    }

    @Override
    public int compareTo(TrendBucket other) {
        int order = from.compareTo(other.from);
        return order != 0 ? order : to.compareTo(other.to);
    }
}
