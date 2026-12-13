package io.github.iy88.project2.feedback.stats;

import java.time.Instant;

/** Read-only feedback aggregates consumed by the administrator statistics view. */
public interface FeedbackMetrics {

    Snapshot snapshot(Instant from, Instant to);

    record Snapshot(long total, long pending, long inProgress, long replied, Long avgReplySeconds,
            long disputeCount, long fallbackCount) {
    }
}
