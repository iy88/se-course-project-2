package io.github.iy88.project2.modelusage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.PaginationLimits;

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
    void missingDailyAnalyticsIsUnavailable() {
        var withoutDaily = new ModelUsageQueries(provider(port), provider(null), new PaginationLimits(100));

        assertThatThrownBy(() -> withoutDaily.summaryWithDaily(window()))
                .isInstanceOfSatisfying(ApiFailure.class, failure ->
                        assertThat(failure.status().value()).isEqualTo(503));
    }

    @Test
    void regularPageReadsOneBoundedSliceAndDropsOnlyTheLookaheadRow() {
        var first = attempt();
        var second = attempt();
        var lookahead = attempt();
        var asOf = Instant.parse("2026-12-08T00:05:00Z");
        when(port.read(filter, 2L, 3)).thenReturn(new ModelUsagePort.AttemptPage(
                List.of(first, second, lookahead), 7, asOf));

        ModelUsageQueries.Attempts page = queries.attempts(window(), 2, 2);

        assertThat(page.items()).containsExactly(first, second);
        assertThat(page.total()).isEqualTo(7);
        assertThat(page.hasNext()).isTrue();
        assertThat(page.page()).isEqualTo(2);
        assertThat(page.size()).isEqualTo(2);
        assertThat(page.asOf()).isEqualTo(asOf);
        verify(port, times(1)).read(filter, 2L, 3);
        verifyNoMoreInteractions(port);
    }

    @Test
    void boundaryPageWithoutLookaheadHasNoNextAndExactFullPageHasNext() {
        var first = attempt();
        var second = attempt();
        when(port.read(filter, 2L, 3)).thenReturn(new ModelUsagePort.AttemptPage(
                List.of(first), 3, Instant.now()));
        when(port.read(filter, 0L, 3)).thenReturn(new ModelUsagePort.AttemptPage(
                List.of(first, second), 2, Instant.now()));

        assertThat(queries.attempts(window(), 1, 2).hasNext()).isFalse();
        assertThat(queries.attempts(window(), 2, 2).hasNext()).isFalse();

        when(port.read(filter, 0L, 3)).thenReturn(new ModelUsagePort.AttemptPage(
                List.of(first, second, attempt()), 3, Instant.now()));

        ModelUsageQueries.Attempts full = queries.attempts(window(), 1, 2);
        assertThat(full.items()).hasSize(2);
        assertThat(full.hasNext()).isTrue();
    }

    @Test
    void pageBeyondTotalReturnsEmptyAfterOneBoundedRead() {
        var asOf = Instant.parse("2026-12-08T00:05:00Z");
        when(port.read(filter, 80L, 21)).thenReturn(new ModelUsagePort.AttemptPage(List.of(), 1, asOf));

        ModelUsageQueries.Attempts page = queries.attempts(window(), 5, 20);

        assertThat(page.items()).isEmpty();
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.hasNext()).isFalse();
        assertThat(page.asOf()).isEqualTo(asOf);
        verify(port).read(filter, 80L, 21);
        verifyNoMoreInteractions(port);
    }

    @Test
    void hugePageUsesLongOffsetAndReturnsEmptyWithoutRejecting() {
        long offset = (Integer.MAX_VALUE - 1L) * 20L;
        var asOf = Instant.parse("2026-12-08T00:05:00Z");
        when(port.read(filter, offset, 21)).thenReturn(new ModelUsagePort.AttemptPage(List.of(), 3, asOf));

        ModelUsageQueries.Attempts page = queries.attempts(window(), Integer.MAX_VALUE, 20);

        assertThat(page.items()).isEmpty();
        assertThat(page.page()).isEqualTo(Integer.MAX_VALUE);
        assertThat(page.size()).isEqualTo(20);
        assertThat(page.total()).isEqualTo(3);
        assertThat(page.hasNext()).isFalse();
        verify(port, times(1)).read(filter, offset, 21);
        verifyNoMoreInteractions(port);
    }

    @Test
    void lastRepresentablePageDoesNotAdvertiseAnInvalidNextPage() {
        long offset = Integer.MAX_VALUE - 1L;
        var first = attempt();
        when(port.read(filter, offset, 2)).thenReturn(new ModelUsagePort.AttemptPage(
                List.of(first, attempt()), offset + 2, Instant.now()));

        ModelUsageQueries.Attempts page = queries.attempts(window(), Integer.MAX_VALUE, 1);

        assertThat(page.items()).containsExactly(first);
        assertThat(page.hasNext()).isFalse();
    }

    @Test
    void filtersReachTheProviderUnchanged() {
        var window = ModelUsageQueries.Window.of(from, to, " model-a ", "search_query", "succeeded");
        when(port.read(window.filter(), 0L, 3)).thenReturn(new ModelUsagePort.AttemptPage(List.of(), 0,
                Instant.now()));

        queries.attempts(window, 1, 2);

        verify(port).read(window.filter(), 0L, 3);
        verifyNoMoreInteractions(port);
    }

    @Test
    void invalidPageIsRejectedWithoutReadingTheProvider() {
        assertThatThrownBy(() -> queries.attempts(window(), 0, 20))
                .isInstanceOfSatisfying(ApiFailure.class, failure ->
                        assertThat(failure.status().value()).isEqualTo(400));
        verify(port, never()).read(any(), anyLong(), anyInt());
    }

    @Test
    void pageSizeAboveLimitIsRejectedWithoutReadingTheProvider() {
        assertThatThrownBy(() -> queries.attempts(window(), 1, 101))
                .isInstanceOfSatisfying(ApiFailure.class, failure ->
                        assertThat(failure.status().value()).isEqualTo(400));
        verify(port, never()).read(any(), anyLong(), anyInt());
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
