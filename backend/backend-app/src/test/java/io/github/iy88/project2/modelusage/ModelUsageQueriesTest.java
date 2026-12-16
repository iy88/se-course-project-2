package io.github.iy88.project2.modelusage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.PaginationLimits;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class ModelUsageQueriesTest {
    private final ModelUsagePort port = mock(ModelUsagePort.class);
    private final ModelUsagePort.DailyAnalytics analytics = mock(ModelUsagePort.DailyAnalytics.class);
    private final ModelUsageQueries queries = new ModelUsageQueries(provider(port), provider(analytics),
            new PaginationLimits(100));
    private final Instant from = Instant.parse("2026-12-01T00:00:00Z");
    private final Instant to = Instant.parse("2026-12-08T00:00:00Z");
    private final ModelUsagePort.Filter filter = new ModelUsagePort.Filter(from, to, null, null, null);

    @Test
    void summaryDelegatesToAuthoritativePort() {
        var totals = new ModelUsagePort.UsageTotals(1, 2, 2, 0, 0, 0, 100L, 20L, 120L, 0);
        var summary = new ModelUsagePort.Summary(Instant.now(), totals,
                List.of(new ModelUsagePort.ModelTotals("dashscope", "qwen3.7-text-embedding-flash", totals)));
        when(port.summarize(filter)).thenReturn(summary);

        assertThat(queries.summary(window()).totals().sentCount()).isEqualTo(2);
    }

    @Test
    void dailyAnalyticsIsUsedWhenRequested() {
        var totals = new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 27L, null, 27L, 0);
        var summary = new ModelUsagePort.Summary(Instant.now(), totals, List.of());
        var bucket = new ModelUsagePort.DailyBucket(from, from.plusSeconds(86_400), totals);
        when(analytics.summarizeWithDaily(filter))
                .thenReturn(new ModelUsagePort.SummaryWithDaily(summary, List.of(bucket)));

        var result = queries.summaryWithDaily(window());

        assertThat(result.daily()).containsExactly(bucket);
        verify(port, never()).summarize(any());
    }

    @Test
    void dailyAnalyticsAcceptsExactlyThirtyOneDays() {
        var start = Instant.parse("2026-11-01T00:00:00Z");
        var end = start.plus(Duration.ofDays(31));
        var window = ModelUsageQueries.Window.of(start, end, null, null, null);
        var totals = new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 27L, null, 27L, 0);
        var summary = new ModelUsagePort.Summary(Instant.now(), totals, List.of());
        var bucket = new ModelUsagePort.DailyBucket(start, end, totals);
        when(analytics.summarizeWithDaily(window.filter()))
                .thenReturn(new ModelUsagePort.SummaryWithDaily(summary, List.of(bucket)));

        var result = queries.summaryWithDaily(window);

        assertThat(result.daily()).containsExactly(bucket);
        verify(analytics).summarizeWithDaily(window.filter());
    }

    @Test
    void dailyAnalyticsRejectsWindowsLongerThanThirtyOneDaysBeforeQueryingProvider() {
        var start = Instant.parse("2026-11-01T00:00:00Z");
        var end = start.plus(Duration.ofDays(31)).plusNanos(1);
        var oversized = ModelUsageQueries.Window.of(start, end, null, null, null);

        assertThatThrownBy(() -> queries.summaryWithDaily(oversized))
                .isInstanceOfSatisfying(ApiFailure.class, failure -> {
                    assertThat(failure.status().value()).isEqualTo(400);
                    assertThat(failure.code()).isEqualTo("INVALID_REQUEST");
                });
        verifyNoInteractions(analytics);
        var withoutDaily = new ModelUsageQueries(provider(port), provider(null), new PaginationLimits(100));
        assertThatThrownBy(() -> withoutDaily.summaryWithDaily(oversized))
                .isInstanceOfSatisfying(ApiFailure.class, failure ->
                        assertThat(failure.status().value()).isEqualTo(400));
    }

    @Test
    void summaryAndAttemptsKeepLongWindowsWithoutChartRestriction() {
        var start = Instant.parse("2026-01-01T00:00:00Z");
        var end = start.plus(Duration.ofDays(45));
        var window = ModelUsageQueries.Window.of(start, end, null, null, null);
        var filter = window.filter();
        var totals = new ModelUsagePort.UsageTotals(0, 0, 0, 0, 0, 0, null, null, null, 0);
        when(port.summarize(filter)).thenReturn(new ModelUsagePort.Summary(Instant.now(), totals, List.of()));
        when(port.read(filter, null, 20)).thenReturn(new ModelUsagePort.AttemptPage(List.of(), 0, null,
                Instant.now()));

        assertThat(queries.summary(window).totals().sentCount()).isZero();
        assertThat(queries.attempts(window, 1, 20).total()).isZero();

        verify(port).summarize(filter);
        verify(port).read(filter, null, 20);
    }

    @Test
    void missingDailyAnalyticsIsUnavailable() {
        var withoutDaily = new ModelUsageQueries(provider(port), provider(null), new PaginationLimits(100));

        assertThatThrownBy(() -> withoutDaily.summaryWithDaily(window()))
                .isInstanceOfSatisfying(ApiFailure.class, failure ->
                        assertThat(failure.status().value()).isEqualTo(503));
    }

    @Test
    void pageWalksCursorAndSlices() {
        var first = attempt();
        var second = attempt();
        var third = attempt();
        when(port.read(filter, null, 2)).thenReturn(new ModelUsagePort.AttemptPage(List.of(first, second), 3,
                "next", Instant.now()));
        when(port.read(filter, "next", 2)).thenReturn(new ModelUsagePort.AttemptPage(List.of(third), 3, null,
                Instant.now()));

        ModelUsageQueries.Attempts page = queries.attempts(window(), 2, 2);

        assertThat(page.items()).containsExactly(third);
        assertThat(page.total()).isEqualTo(3);
        assertThat(page.hasNext()).isFalse();
        assertThat(page.page()).isEqualTo(2);
    }

    @Test
    void pageFallbackDiscardsPrecedingPagesAndSlicesTheRequestedWindow() {
        var first = attempt();
        var second = attempt();
        var third = attempt();
        var fourth = attempt();
        var fifth = attempt();
        var sixth = attempt();
        var asOf = Instant.parse("2026-12-08T00:05:00Z");
        when(port.read(filter, null, 2)).thenReturn(new ModelUsagePort.AttemptPage(
                List.of(first, second), 7, "c1", asOf));
        when(port.read(filter, "c1", 4)).thenReturn(new ModelUsagePort.AttemptPage(
                List.of(third, fourth, fifth, sixth), 7, "c2", asOf));

        ModelUsageQueries.Attempts page = queries.attempts(window(), 3, 2);

        assertThat(page.items()).containsExactly(fifth, sixth);
        assertThat(page.total()).isEqualTo(7);
        assertThat(page.hasNext()).isTrue();
        assertThat(page.asOf()).isEqualTo(asOf);
    }

    @Test
    void pageBeyondTotalReturnsEmptyAfterOneRead() {
        when(port.read(filter, null, 20)).thenReturn(new ModelUsagePort.AttemptPage(List.of(attempt()), 1,
                null, Instant.now()));

        ModelUsageQueries.Attempts page = queries.attempts(window(), 5, 20);

        assertThat(page.items()).isEmpty();
        assertThat(page.hasNext()).isFalse();
        verify(port).read(filter, null, 20);
    }

    @Test
    void deepPageIsRejectedWithoutWalking() {
        assertThatThrownBy(() -> queries.attempts(window(), 1_000_000, 20))
                .isInstanceOfSatisfying(ApiFailure.class, failure ->
                        assertThat(failure.status().value()).isEqualTo(400));
        verify(port, never()).read(any(), any(), any(Integer.class));
    }

    @Test
    void hasNextDoesNotPointAtAPageRejectedByTheCursorOffsetLimit() {
        long total = 10_040;
        var asOf = Instant.parse("2026-12-08T00:05:00Z");
        when(port.read(eq(filter), isNull(), anyInt())).thenAnswer(invocation -> {
            int batch = invocation.getArgument(2);
            return new ModelUsagePort.AttemptPage(attempts(Math.min(batch, (int) total)), total,
                    String.valueOf(batch), asOf);
        });
        when(port.read(eq(filter), anyString(), anyInt())).thenAnswer(invocation -> {
            int start = Integer.parseInt(invocation.getArgument(1));
            int batch = invocation.getArgument(2);
            int count = Math.min(batch, (int) total - start);
            int next = start + count;
            return new ModelUsagePort.AttemptPage(attempts(count), total,
                    next < total ? String.valueOf(next) : null, asOf);
        });

        ModelUsageQueries.Attempts lastAllowed = queries.attempts(window(), 500, 20);
        ModelUsageQueries.Attempts capped = queries.attempts(window(), 501, 20);

        assertThat(lastAllowed.items()).hasSize(20);
        assertThat(lastAllowed.hasNext()).isTrue();
        assertThat(capped.items()).hasSize(20);
        assertThat(capped.hasNext()).isFalse();
    }

    @Test
    void unavailablePortReportsServiceUnavailable() {
        var unavailable = new ModelUsageQueries(provider(null), provider(null), new PaginationLimits(100));

        assertThatThrownBy(() -> unavailable.summary(window())).isInstanceOfSatisfying(ApiFailure.class, failure ->
                assertThat(failure.status().value()).isEqualTo(503));
    }

    @Test
    void invalidWindowIsRejected() {
        assertThatThrownBy(() -> ModelUsageQueries.Window.of(to, from, null, null, null))
                .isInstanceOfSatisfying(ApiFailure.class, failure ->
                        assertThat(failure.status().value()).isEqualTo(400));
    }

    @Test
    void unknownPurposeIsRejected() {
        assertThatThrownBy(() -> ModelUsageQueries.Window.of(from, to, null, "asking", null))
                .isInstanceOfSatisfying(ApiFailure.class, failure ->
                        assertThat(failure.status().value()).isEqualTo(400));
    }

    @Test
    void filtersAreNormalized() {
        var window = ModelUsageQueries.Window.of(from, to, " model-a ", "search_query", "succeeded");

        assertThat(window.filter().model()).isEqualTo("model-a");
        assertThat(window.filter().purpose()).isEqualTo(ModelUsagePort.Purpose.SEARCH_QUERY);
        assertThat(window.filter().outcome()).isEqualTo(ModelUsagePort.Outcome.SUCCEEDED);
    }

    private ModelUsageQueries.Window window() {
        return new ModelUsageQueries.Window(filter);
    }

    private static List<ModelUsagePort.Attempt> attempts(int count) {
        return java.util.stream.IntStream.range(0, count).mapToObj(index -> attempt()).toList();
    }

    private static ModelUsagePort.Attempt attempt() {
        return new ModelUsagePort.Attempt(UUID.randomUUID(), "dashscope", "qwen3.7-text-embedding-flash",
                ModelUsagePort.Operation.EMBEDDING, ModelUsagePort.Purpose.SEARCH_QUERY, Instant.now(),
                ModelUsagePort.Outcome.SUCCEEDED, 120L, 3, 1024, 27L, null, 27L, "provider-123", null, null);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
