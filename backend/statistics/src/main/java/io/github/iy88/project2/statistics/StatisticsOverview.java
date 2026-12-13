package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.feedback.stats.FeedbackMetrics;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/** Administrator statistics: learning aggregates plus feedback and model usage snapshots. */
@Service
public class StatisticsOverview {
    private final LearningStatistics learning;
    private final ObjectProvider<FeedbackMetrics> feedbackMetrics;
    private final ObjectProvider<ModelUsagePort> modelUsage;

    public StatisticsOverview(LearningStatistics learning, ObjectProvider<FeedbackMetrics> feedbackMetrics,
            ObjectProvider<ModelUsagePort> modelUsage) {
        this.learning = learning;
        this.feedbackMetrics = feedbackMetrics;
        this.modelUsage = modelUsage;
    }

    public View read(String period, String objectType, UUID objectId) {
        Duration duration = period(period);
        Instant asOf = Instant.now();
        Instant from = asOf.minus(duration);
        LearningViews.LearningAggregates aggregates = learning.read(objectType, objectId, from, asOf);
        return new View(duration, aggregates, feedback(from, asOf), model(from, asOf), aggregates.asOf());
    }

    private FeedbackMetrics.Snapshot feedback(Instant from, Instant to) {
        FeedbackMetrics metrics = feedbackMetrics.getIfAvailable();
        if (metrics == null) {
            throw new LearningFailure(503, "STATISTICS_UNAVAILABLE", "Statistics are temporarily unavailable.");
        }
        return metrics.snapshot(from, to);
    }

    private ModelUsagePort.Summary model(Instant from, Instant to) {
        ModelUsagePort port = modelUsage.getIfAvailable();
        if (port == null) {
            throw new LearningFailure(503, "STATISTICS_UNAVAILABLE", "Statistics are temporarily unavailable.");
        }
        return port.summarize(new ModelUsagePort.Filter(from, to, null, null, null));
    }

    private static Duration period(String period) {
        if (period == null || period.equals("7d")) {
            return Duration.ofDays(7);
        }
        if (period.equals("30d")) {
            return Duration.ofDays(30);
        }
        throw new LearningFailure(400, "INVALID_REQUEST", "Invalid period.");
    }

    public record View(Duration period, LearningViews.LearningAggregates learning, FeedbackMetrics.Snapshot feedback,
            ModelUsagePort.Summary llm, Instant asOf) {
    }
}
