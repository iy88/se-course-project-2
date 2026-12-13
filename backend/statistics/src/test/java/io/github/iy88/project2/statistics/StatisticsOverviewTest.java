package io.github.iy88.project2.statistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.feedback.stats.FeedbackMetrics;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class StatisticsOverviewTest {
    private final LearningStatistics learning = mock(LearningStatistics.class);
    private final FeedbackMetrics feedback = mock(FeedbackMetrics.class);
    private final ModelUsagePort model = mock(ModelUsagePort.class);

    @Test
    void defaultsToSevenDaysAndProjectsEverySection() {
        var aggregates = new LearningViews.LearningAggregates(Instant.now(), null, 1, 2, 3, 4);
        when(learning.read(any(), any(), any(), any())).thenReturn(aggregates);
        var snapshot = new FeedbackMetrics.Snapshot(1, 0, 1, 0, null, 0, 0);
        when(feedback.snapshot(any(), any())).thenReturn(snapshot);
        var totals = new ModelUsagePort.UsageTotals(0, 0, 0, 0, 0, 0, null, null, null, 0);
        when(model.summarize(any())).thenReturn(new ModelUsagePort.Summary(Instant.now(), totals, List.of()));

        var view = new StatisticsOverview(learning, provider(feedback), provider(model)).read(null, null, null);

        assertThat(view.period()).isEqualTo(Duration.ofDays(7));
        assertThat(view.feedback()).isEqualTo(snapshot);
        assertThat(view.llm().totals()).isEqualTo(totals);
    }

    @Test
    void supportsThirtyDayWindow() {
        when(learning.read(any(), any(), any(), any())).thenReturn(
                new LearningViews.LearningAggregates(Instant.now(), null, 0, 0, 0, 0));
        when(feedback.snapshot(any(), any())).thenReturn(new FeedbackMetrics.Snapshot(0, 0, 0, 0, null, 0, 0));
        when(model.summarize(any())).thenReturn(new ModelUsagePort.Summary(Instant.now(),
                new ModelUsagePort.UsageTotals(0, 0, 0, 0, 0, 0, null, null, null, 0), List.of()));

        assertThat(new StatisticsOverview(learning, provider(feedback), provider(model)).read("30d", null, null)
                .period()).isEqualTo(Duration.ofDays(30));
    }

    @Test
    void rejectsUnknownPeriod() {
        assertThatThrownBy(() -> new StatisticsOverview(learning, provider(feedback), provider(model))
                .read("1y", null, null))
                .isInstanceOfSatisfying(LearningFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo("INVALID_REQUEST"));
    }

    @Test
    void missingFeedbackMetricsIsUnavailable() {
        when(learning.read(any(), any(), any(), any())).thenReturn(
                new LearningViews.LearningAggregates(Instant.now(), null, 0, 0, 0, 0));

        assertThatThrownBy(() -> new StatisticsOverview(learning, provider(null), provider(model))
                .read("7d", null, null))
                .isInstanceOfSatisfying(LearningFailure.class, failure ->
                        assertThat(failure.status()).isEqualTo(503));
    }

    @Test
    void missingModelUsageIsUnavailable() {
        when(learning.read(any(), any(), any(), any())).thenReturn(
                new LearningViews.LearningAggregates(Instant.now(), null, 0, 0, 0, 0));
        when(feedback.snapshot(any(), any())).thenReturn(new FeedbackMetrics.Snapshot(0, 0, 0, 0, null, 0, 0));

        assertThatThrownBy(() -> new StatisticsOverview(learning, provider(feedback), provider(null))
                .read("7d", null, null))
                .isInstanceOfSatisfying(LearningFailure.class, failure ->
                        assertThat(failure.status()).isEqualTo(503));
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
