package io.github.iy88.project2.feedback;

import io.github.iy88.project2.core.time.TrendBucket;
import io.github.iy88.project2.feedback.stats.FeedbackMetrics;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Feedback aggregates with hourly or daily submission and reply buckets. */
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
        Map<TrendBucket, Long> submitted = byBucket(feedbacks.dailySubmitted(from, to), from, to);
        Map<TrendBucket, Long> replied = byBucket(feedbacks.dailyReplied(from, to), from, to);
        var buckets = new TreeSet<TrendBucket>();
        buckets.addAll(submitted.keySet());
        buckets.addAll(replied.keySet());
        List<Daily> daily = buckets.stream().map(day -> {
            return new Daily(day.from(), day.to(), submitted.getOrDefault(day, 0L),
                    replied.getOrDefault(day, 0L));
        }).toList();
        return new View(snapshot, from, to, Instant.now(), daily);
    }

    private static Map<TrendBucket, Long> byBucket(List<Object[]> rows, Instant from, Instant to) {
        Map<TrendBucket, Long> counts = new HashMap<>();
        for (Object[] row : rows) {
            counts.put(TrendBucket.of(row[0], from, to), ((Number) row[1]).longValue());
        }
        return counts;
    }

    public record Daily(Instant bucketFrom, Instant bucketTo, long submitted, long replied) {
    }

    public record View(FeedbackMetrics.Snapshot totals, Instant from, Instant to, Instant asOf, List<Daily> daily) {
    }
}
