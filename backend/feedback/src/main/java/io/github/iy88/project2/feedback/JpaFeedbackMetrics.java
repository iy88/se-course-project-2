package io.github.iy88.project2.feedback;

import io.github.iy88.project2.feedback.stats.FeedbackMetrics;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** JPA-backed feedback aggregates consumed by the administrator statistics view. */
@Component
public class JpaFeedbackMetrics implements FeedbackMetrics {
    private final FeedbackRepository feedbacks;

    JpaFeedbackMetrics(FeedbackRepository feedbacks) {
        this.feedbacks = feedbacks;
    }

    @Override
    @Transactional(readOnly = true)
    public Snapshot snapshot(Instant from, Instant to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        return new Snapshot(feedbacks.countSubmitted(from, to),
                feedbacks.countByStage(from, to, FeedbackStage.PENDING),
                feedbacks.countByStage(from, to, FeedbackStage.IN_PROGRESS),
                feedbacks.countByStage(from, to, FeedbackStage.REPLIED),
                averageReplySeconds(from, to),
                feedbacks.countDisputes(from, to),
                feedbacks.countFallbacks(from, to));
    }

    private Long averageReplySeconds(Instant from, Instant to) {
        List<Object[]> replies = feedbacks.replyDurations(from, to);
        if (replies.isEmpty()) {
            return null;
        }
        long seconds = 0;
        for (Object[] reply : replies) {
            seconds += Duration.between((Instant) reply[1], (Instant) reply[0]).toSeconds();
        }
        return Math.round((double) seconds / replies.size());
    }
}
