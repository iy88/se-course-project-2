package io.github.iy88.project2.statistics;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/** UTC day buckets that intersect a half-open window; the first and last may be partial. */
final class DayBuckets {
    private DayBuckets() {
    }

    record Window(Instant from, Instant to) {
    }

    static List<Window> between(Instant from, Instant to) {
        List<Window> windows = new ArrayList<>();
        LocalDate day = from.atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate last = to.minusNanos(1).atZone(ZoneOffset.UTC).toLocalDate();
        while (!day.isAfter(last)) {
            Instant start = day.atStartOfDay(ZoneOffset.UTC).toInstant();
            Instant end = day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
            windows.add(new Window(start.isBefore(from) ? from : start, end.isAfter(to) ? to : end));
            day = day.plusDays(1);
        }
        return windows;
    }

    static Instant startOfDay(Instant timestamp) {
        return timestamp.atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant();
    }
}
