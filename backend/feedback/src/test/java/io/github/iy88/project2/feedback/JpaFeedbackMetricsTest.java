package io.github.iy88.project2.feedback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

class JpaFeedbackMetricsTest {
    private static final Instant FROM = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-08T00:00:00Z");

    private final FeedbackRepository feedbacks = mock(FeedbackRepository.class);
    private final JpaFeedbackMetrics metrics = new JpaFeedbackMetrics(feedbacks);

    @Test
    void reportsStageCountsAndTheAverageReplySecondsOfTheWindow() {
        when(feedbacks.countSubmitted(FROM, TO)).thenReturn(5L);
        when(feedbacks.countByStage(FROM, TO, FeedbackStage.PENDING)).thenReturn(1L);
        when(feedbacks.countByStage(FROM, TO, FeedbackStage.IN_PROGRESS)).thenReturn(2L);
        when(feedbacks.countByStage(FROM, TO, FeedbackStage.REPLIED)).thenReturn(2L);
        when(feedbacks.replyDurations(FROM, TO)).thenReturn(List.of(
                new Object[] {FROM.plusSeconds(120), FROM},
                new Object[] {FROM.plusSeconds(240), FROM.plusSeconds(60)}));
        when(feedbacks.countDisputes(FROM, TO)).thenReturn(1L);
        when(feedbacks.countFallbacks(FROM, TO)).thenReturn(2L);

        var snapshot = metrics.snapshot(FROM, TO);

        assertThat(snapshot.total()).isEqualTo(5);
        assertThat(snapshot.pending()).isEqualTo(1);
        assertThat(snapshot.inProgress()).isEqualTo(2);
        assertThat(snapshot.replied()).isEqualTo(2);
        assertThat(snapshot.avgReplySeconds()).isEqualTo(150);
        assertThat(snapshot.disputeCount()).isEqualTo(1);
        assertThat(snapshot.fallbackCount()).isEqualTo(2);
    }

    @Test
    void reportsAnUnknownAverageWhenNoReplyWasRecordedInTheWindow() {
        when(feedbacks.replyDurations(FROM, TO)).thenReturn(List.of());

        var snapshot = metrics.snapshot(FROM, TO);

        assertThat(snapshot.total()).isZero();
        assertThat(snapshot.avgReplySeconds()).isNull();
    }
}
