package io.github.iy88.project2.feedback;

import io.github.iy88.project2.feedback.stats.FeedbackMetrics;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Feedback aggregates with UTC daily submission and reply buckets for the statistics pages. */
@Service
public class FeedbackStatistics {
    private final JpaFeedbackMetrics metrics;
    private final FeedbackRepository feedbacks;

    public FeedbackStatistics(JpaFeedbackMetrics metrics, FeedbackRepository feedbacks) {
        this.metrics = metrics;
        this.feedbacks = feedbacks;
    }

    @Transactional(readOnly = true)
    public View read(Instant from, Instant to) {
        FeedbackMetrics.Snapshot snapshot = metrics.snapshot(from, to);
        Map<Instant, Long> submitted = byDay(feedbacks.dailySubmitted(from, to));
        Map<Instant, Long> replied = byDay(feedbacks.dailyReplied(from, to));
        List<Daily> daily = new ArrayList<>();
        for (UtcDays.Window window : UtcDays.between(from, to)) {
            Instant day = UtcDays.startOfDay(window.from());
            daily.add(new Daily(window.from(), window.to(), submitted.getOrDefault(day, 0L),
                    replied.getOrDefault(day, 0L)));
        }
        return new View(snapshot, from, to, Instant.now(), daily);
    }

    private static Map<Instant, Long> byDay(List<Object[]> rows) {
        Map<Instant, Long> counts = new HashMap<>();
        for (Object[] row : rows) {
            counts.put(dayOf(row[0]), ((Number) row[1]).longValue());
        }
        return counts;
    }

    private static Instant dayOf(Object value) {
        if (value instanceof java.time.LocalDate date) {
            return date.atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
        }
        if (value instanceof java.sql.Date date) {
            return date.toLocalDate().atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
        }
        return ((java.sql.Timestamp) value).toInstant();
    }

    public record Daily(Instant bucketFrom, Instant bucketTo, long submitted, long replied) {
    }

    public record View(FeedbackMetrics.Snapshot totals, Instant from, Instant to, Instant asOf, List<Daily> daily) {
    }
}
