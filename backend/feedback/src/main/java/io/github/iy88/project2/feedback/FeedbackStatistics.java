package io.github.iy88.project2.feedback;

import io.github.iy88.project2.feedback.stats.FeedbackMetrics;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Feedback aggregates with Asia/Shanghai fact-day submission and reply buckets. */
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
        Map<LocalDate, Long> submitted = byDay(feedbacks.dailySubmitted(from, to));
        Map<LocalDate, Long> replied = byDay(feedbacks.dailyReplied(from, to));
        var factDays = new TreeSet<LocalDate>();
        factDays.addAll(submitted.keySet());
        factDays.addAll(replied.keySet());
        List<Daily> daily = factDays.stream().map(day -> {
            FeedbackDays.Window window = FeedbackDays.clip(day, from, to);
            return new Daily(window.from(), window.to(), submitted.getOrDefault(day, 0L),
                    replied.getOrDefault(day, 0L));
        }).toList();
        return new View(snapshot, from, to, Instant.now(), daily);
    }

    private static Map<LocalDate, Long> byDay(List<Object[]> rows) {
        Map<LocalDate, Long> counts = new HashMap<>();
        for (Object[] row : rows) {
            counts.put(FeedbackDays.dateOf(row[0]), ((Number) row[1]).longValue());
        }
        return counts;
    }

    public record Daily(Instant bucketFrom, Instant bucketTo, long submitted, long replied) {
    }

    public record View(FeedbackMetrics.Snapshot totals, Instant from, Instant to, Instant asOf, List<Daily> daily) {
    }
}
