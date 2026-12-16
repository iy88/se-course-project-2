package io.github.iy88.project2.feedback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.feedback.stats.FeedbackMetrics;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

class FeedbackStatisticsTest {
    private final JpaFeedbackMetrics metrics = mock(JpaFeedbackMetrics.class);
    private final FeedbackRepository repository = mock(FeedbackRepository.class);
    private final FeedbackStatistics statistics = new FeedbackStatistics(metrics, repository);
    private final Instant from = Instant.parse("2026-12-01T00:00:00Z");
    private final Instant to = Instant.parse("2026-12-03T00:00:00Z");

    @Test
    void returnsOnlyFactDaysWithAsiaShanghaiWindowsClippedToTheQuery() {
        when(metrics.snapshot(from, to)).thenReturn(new FeedbackMetrics.Snapshot(3, 1, 1, 1, 120L, 0, 0));
        when(repository.dailySubmitted(from, to)).thenReturn(List.<Object[]>of(new Object[] {
                java.sql.Date.valueOf(LocalDate.of(2026, 12, 1)), 2L}));
        when(repository.dailyReplied(from, to)).thenReturn(List.<Object[]>of(new Object[] {
                java.sql.Date.valueOf(LocalDate.of(2026, 12, 3)), 1L}));

        var view = statistics.read(from, to);

        assertThat(view.daily()).hasSize(2);
        var first = view.daily().getFirst();
        assertThat(first.bucketFrom()).isEqualTo(from);
        assertThat(first.bucketTo()).isEqualTo(Instant.parse("2026-12-01T16:00:00Z"));
        assertThat(first.submitted()).isEqualTo(2);
        assertThat(first.replied()).isZero();
        var last = view.daily().getLast();
        assertThat(last.bucketFrom()).isEqualTo(Instant.parse("2026-12-02T16:00:00Z"));
        assertThat(last.bucketTo()).isEqualTo(to);
        assertThat(last.submitted()).isZero();
        assertThat(last.replied()).isEqualTo(1);
    }

    @Test
    void mergesBothMeasuresWhenTheyOccurOnTheSameFactDay() {
        when(metrics.snapshot(from, to)).thenReturn(new FeedbackMetrics.Snapshot(3, 0, 1, 2, null, 1, 0));
        when(repository.dailySubmitted(from, to)).thenReturn(List.<Object[]>of(new Object[] {
                java.sql.Date.valueOf(LocalDate.of(2026, 12, 2)), 3L}));
        when(repository.dailyReplied(from, to)).thenReturn(List.<Object[]>of(new Object[] {
                java.sql.Date.valueOf(LocalDate.of(2026, 12, 2)), 1L}));

        var daily = statistics.read(from, to).daily();

        assertThat(daily).singleElement().satisfies(bucket -> {
            assertThat(bucket.bucketFrom()).isEqualTo(Instant.parse("2026-12-01T16:00:00Z"));
            assertThat(bucket.bucketTo()).isEqualTo(Instant.parse("2026-12-02T16:00:00Z"));
            assertThat(bucket.submitted()).isEqualTo(3);
            assertThat(bucket.replied()).isEqualTo(1);
        });
    }

    @Test
    void emptyDailyFactsStayEmptyWithoutSynthesizingZeroDays() {
        when(metrics.snapshot(from, to)).thenReturn(new FeedbackMetrics.Snapshot(0, 0, 0, 0, null, 0, 0));
        when(repository.dailySubmitted(from, to)).thenReturn(List.of());
        when(repository.dailyReplied(from, to)).thenReturn(List.of());

        assertThat(statistics.read(from, to).daily()).isEmpty();
    }
}
