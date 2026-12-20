package io.github.iy88.project2.modelusage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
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
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class ModelUsageQueriesTest {
    private final ModelUsagePort port = mock(ModelUsagePort.class);
    private final ModelUsagePort.DailyAnalytics analytics = mock(ModelUsagePort.DailyAnalytics.class);
    private final ModelUsageQueries queries = new ModelUsageQueries(port, analytics, new PaginationLimits(100));
    private final Instant from = Instant.parse("2026-12-01T00:00:00Z");
    private final Instant to = Instant.parse("2026-12-08T00:00:00Z");
    private final ModelUsagePort.Filter filter = new ModelUsagePort.Filter(from, to, null, null, null);

    @Test
    void summaryDelegatesToAuthoritativePort() {
        var totals = new ModelUsagePort.UsageTotals(1, 2, 2, 0, 0, 0, 100L, 20L, 120L, 0);
        var summary = new ModelUsagePort.Summary(Instant.now(), totals,
                List.of(new ModelUsagePort.ModelTotals("dashscope", "qwen3.7-text-embedding-flash", totals)));
        when(port.summarize(filter)).thenReturn(summary);

        assertThat(queries.summary(window(), false).summary().totals().sentCount()).isEqualTo(2);
    }

    @Test
    void dailyAnalyticsIsUsedWhenRequested() {
        var totals = new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 27L, 0L, 27L, 0);
        var summary = new ModelUsagePort.Summary(Instant.now(), totals, List.of());
        var bucket = new ModelUsagePort.DailyBucket(from, from.plusSeconds(86_400), totals);
        when(analytics.summarizeWithDaily(filter))
                .thenReturn(new ModelUsagePort.SummaryWithDaily(summary, List.of(bucket)));

        var result = queries.summary(window(), true);

        assertThat(result.daily()).containsExactly(bucket);
        verify(port, never()).summarize(any());
    }

    @Test
    void dailyAnalyticsEnforcesThirtyOneDayWindow() {
        var start = Instant.parse("2026-11-01T00:00:00Z");
        var end = start.plus(Duration.ofDays(31));
        var window = ModelUsageQueries.Window.of(start, end, null, null, null);
        var totals = new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 27L, 0L, 27L, 0);
        var summary = new ModelUsagePort.Summary(Instant.now(), totals, List.of());
        var bucket = new ModelUsagePort.DailyBucket(start, end, totals);
        when(analytics.summarizeWithDaily(window.filter()))
                .thenReturn(new ModelUsagePort.SummaryWithDaily(summary, List.of(bucket)));

        assertThat(queries.summary(window, true).daily()).containsExactly(bucket);
        verify(analytics).summarizeWithDaily(window.filter());
        org.mockito.Mockito.reset(analytics);

        var oversized = ModelUsageQueries.Window.of(start, end.plusNanos(1), null, null, null);
        assertThatThrownBy(() -> queries.summary(oversized, true))
                .isInstanceOfSatisfying(ApiFailure.class, failure -> {
                    assertThat(failure.status().value()).isEqualTo(400);
                    assertThat(failure.code()).isEqualTo("INVALID_REQUEST");
                });
        verifyNoInteractions(analytics);
    }
    @Test
    void summaryAndAttemptsKeepLongWindowsWithoutChartRestriction() {
        var start = Instant.parse("2026-01-01T00:00:00Z");
        var end = start.plus(Duration.ofDays(45));
        var window = ModelUsageQueries.Window.of(start, end, null, null, null);
        var filter = window.filter();
        var totals = new ModelUsagePort.UsageTotals(0, 0, 0, 0, 0, 0, 0L, 0L, 0L, 0);
        when(port.summarize(filter)).thenReturn(new ModelUsagePort.Summary(Instant.now(), totals, List.of()));
        when(port.read(filter, 1, 20)).thenReturn(new ModelUsagePort.AttemptPage(List.of(), 0, false,
                Instant.now()));

        assertThat(queries.summary(window, false).summary().totals().sentCount()).isZero();
        assertThat(queries.attempts(window, 1, 20).total()).isZero();

        verify(port).summarize(filter);
        verify(port).read(filter, 1, 20);
    }

    @Test
    void attemptsDelegateRequestedPageAndReturnAnEmptyPageBeyondTheEnd() {
        var first = attempt();
        var second = attempt();
        var asOf = Instant.parse("2026-12-08T00:05:00Z");
        when(port.read(filter, 2, 2)).thenReturn(new ModelUsagePort.AttemptPage(
                List.of(first, second), 7, true, asOf));
        when(port.read(filter, 5, 20)).thenReturn(new ModelUsagePort.AttemptPage(
                List.of(), 1, false, asOf));

        ModelUsageQueries.Attempts page = queries.attempts(window(), 2, 2);

        assertThat(page.items()).extracting(UsageFacts.Attempt::callId).containsExactly(first.callId(), second.callId());
        assertThat(page.page()).isEqualTo(2);
        assertThat(page.size()).isEqualTo(2);
        assertThat(page.total()).isEqualTo(7);
        assertThat(page.hasNext()).isTrue();
        assertThat(page.asOf()).isEqualTo(asOf);
        verify(port).read(filter, 2, 2);

        ModelUsageQueries.Attempts beyond = queries.attempts(window(), 5, 20);
        assertThat(beyond.items()).isEmpty();
        assertThat(beyond.total()).isOne();
        assertThat(beyond.hasNext()).isFalse();
        assertThat(beyond.asOf()).isEqualTo(asOf);
        verify(port).read(filter, 5, 20);
    }
    @Test
    void lastAllowedOffsetIsReadAndProviderHasNextIsPreserved() {
        var asOf = Instant.parse("2026-12-08T00:05:00Z");
        when(port.read(filter, 501, 20)).thenReturn(new ModelUsagePort.AttemptPage(
                attempts(20), 10_040, false, asOf));

        ModelUsageQueries.Attempts page = queries.attempts(window(), 501, 20);

        assertThat(page.items()).hasSize(20);
        assertThat(page.hasNext()).isFalse();
        verify(port).read(filter, 501, 20);
    }

    @Test
    void pageOffsetBeyondTheSharedBoundIsRejectedWithoutReadingProvider() {
        assertThatThrownBy(() -> queries.attempts(window(), 502, 20))
                .isInstanceOfSatisfying(ApiFailure.class, failure -> {
                    assertThat(failure.status().value()).isEqualTo(400);
                    assertThat(failure.code()).isEqualTo("INVALID_REQUEST");
                });
        assertThatThrownBy(() -> queries.attempts(window(), Integer.MAX_VALUE, 100))
                .isInstanceOfSatisfying(ApiFailure.class, failure -> {
                    assertThat(failure.status().value()).isEqualTo(400);
                    assertThat(failure.code()).isEqualTo("INVALID_REQUEST");
                });
        verify(port, never()).read(any(), anyInt(), anyInt());
    }

    @Test
    void invalidPageOrSizeIsRejectedWithoutReadingProvider() {
        assertThatThrownBy(() -> queries.attempts(window(), 0, 20))
                .isInstanceOfSatisfying(ApiFailure.class, failure ->
                        assertThat(failure.status().value()).isEqualTo(400));
        assertThatThrownBy(() -> queries.attempts(window(), 1, 101))
                .isInstanceOfSatisfying(ApiFailure.class, failure ->
                        assertThat(failure.status().value()).isEqualTo(400));
        verify(port, never()).read(any(), anyInt(), anyInt());
    }

    @Test
    void windowValidationNormalizesFiltersAndRejectsInvalidValues() {
        var window = ModelUsageQueries.Window.of(from, to, " provider-a ", " model-a ", "search_query",
                "succeeded");

        assertThat(window.filter().provider()).isEqualTo("provider-a");
        assertThat(window.filter().model()).isEqualTo("model-a");
        assertThat(window.filter().purpose()).isEqualTo(ModelUsagePort.Purpose.SEARCH_QUERY);
        assertThat(window.filter().outcome()).isEqualTo(ModelUsagePort.Outcome.SUCCEEDED);
        var modelOnly = ModelUsageQueries.Window.of(from, to, "model-a", "search_query", null);
        assertThat(modelOnly.filter().provider()).isNull();
        assertThat(modelOnly.filter().model()).isEqualTo("model-a");
        var blankProvider = ModelUsageQueries.Window.of(from, to, "  ", "model-a", null, null);
        assertThat(blankProvider.filter().provider()).isNull();
        assertThatThrownBy(() -> ModelUsageQueries.Window.of(to, from, null, null, null))
                .isInstanceOfSatisfying(ApiFailure.class, failure ->
                        assertThat(failure.status().value()).isEqualTo(400));
        assertThatThrownBy(() -> ModelUsageQueries.Window.of(from, to, null, "asking", null))
                .isInstanceOfSatisfying(ApiFailure.class, failure ->
                        assertThat(failure.status().value()).isEqualTo(400));
    }

    @Test
    void providerAndModelFilterIsSharedBySummaryDailyAndAttempts() {
        var filtered = ModelUsageQueries.Window.of(from, to, "provider-a", "shared-model",
                "search_query", "succeeded").filter();
        assertThat(filtered.provider()).isEqualTo("provider-a");
        assertThat(filtered.model()).isEqualTo("shared-model");
        var totals = new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 27L, 0L, 27L, 0);
        var summary = new ModelUsagePort.Summary(Instant.now(), totals,
                List.of(new ModelUsagePort.ModelTotals("provider-a", "shared-model", totals)));
        var bucket = new ModelUsagePort.DailyBucket(from, to, totals);
        when(port.summarize(filtered)).thenReturn(summary);
        when(analytics.summarizeWithDaily(filtered))
                .thenReturn(new ModelUsagePort.SummaryWithDaily(summary, List.of(bucket)));
        when(port.read(filtered, 1, 20))
                .thenReturn(new ModelUsagePort.AttemptPage(List.of(attempt()), 1, false, Instant.now()));

        var window = ModelUsageQueries.Window.of(from, to, "provider-a", "shared-model",
                "search_query", "succeeded");
        assertThat(queries.summary(window, false).summary().byModel().getFirst().provider()).isEqualTo("provider-a");
        assertThat(queries.summary(window, true).daily()).containsExactly(bucket);
        assertThat(queries.attempts(window, 1, 20).total()).isOne();

        verify(port).summarize(filtered);
        verify(analytics).summarizeWithDaily(filtered);
        verify(port).read(filtered, 1, 20);
    }

    @Test
    void qaFiltersNeverFallBackToUnfilteredLegacyFacts() {
        for (String purpose : List.of("QA_PLAN", "QA_QUERY", "QA_RERANK", "QA_GENERATION")) {
            var window = ModelUsageQueries.Window.of(from, to, "provider-a", "shared-model", purpose, null);
            assertThat(window.qaPurpose()).isEqualTo(purpose);
            assertThatThrownBy(() -> queries.summary(window, false)).isInstanceOfSatisfying(ApiFailure.class,
                    failure -> assertThat(failure.status().value()).isEqualTo(503));
            assertThatThrownBy(() -> queries.attempts(window, 1, 20)).isInstanceOfSatisfying(ApiFailure.class,
                    failure -> assertThat(failure.status().value()).isEqualTo(503));
        }
        verifyNoInteractions(port, analytics);
    }

    @Test
    void keepsReportedCacheZeroAndUnconfirmedDispatchDistinctWithOneFilteredReadPerView() {
        var source = mock(UsageFacts.class);
        var reader = new ModelUsageQueries(port, analytics, new PaginationLimits(100), Optional.of(source));
        var controller = new ModelUsageController(reader);
        var window = ModelUsageQueries.Window.of(from, to, "provider-a", "shared-model", "QA_GENERATION", null);
        var totals = new ModelUsagePort.UsageTotals(1, 2, 1, 0, 1, 0, 4L, 1L, 5L, 1);
        var summary = new ModelUsagePort.Summary(to, totals,
                List.of(new ModelUsagePort.ModelTotals("provider-a", "shared-model", totals)));
        when(source.summarize(window, true)).thenReturn(new UsageFacts.Snapshot(summary,
                List.of(new ModelUsagePort.DailyBucket(from, from.plusSeconds(3600), totals)), 0L,
                Map.of(new UsageFacts.ModelKey("provider-a", "shared-model"), 0L), Map.of(from, 0L)));
        var item = new UsageFacts.Attempt(UUID.randomUUID(), "provider-a", "shared-model",
                ModelUsagePort.Operation.GENERATION, "QA_GENERATION", from, ModelUsagePort.Outcome.UNKNOWN,
                null, 1, null, null, null, null, null, null, null, null, null);
        when(source.read(window, 2, 1)).thenReturn(new UsageFacts.Page(List.of(item), 4, true, to));

        var view = controller.summary(from, to, "provider-a", "shared-model", "QA_GENERATION", null, true);
        assertThat(view.calls()).isEqualTo(2);
        assertThat(view.prepared()).isOne();
        assertThat(view.unknownUsage()).isOne();
        assertThat(view.cacheHitInputTokens()).isZero();
        assertThat(view.byModel().getFirst().cacheHitInputTokens()).isZero();
        assertThat(view.daily().getFirst().cacheHitInputTokens()).isZero();
        var page = controller.attempts(from, to, "provider-a", "shared-model", "QA_GENERATION", null, 2, 1);
        assertThat(page.total()).isEqualTo(4);
        assertThat(page.items().getFirst().cacheHitInputTokens()).isNull();
        assertThat(page.items().getFirst().sent()).isNull();
        verify(source).read(window, 2, 1);
        verify(source).summarize(window, true);
        verifyNoInteractions(port, analytics);
    }

    private ModelUsageQueries.Window window() {
        return new ModelUsageQueries.Window(filter, null);
    }

    private static List<ModelUsagePort.Attempt> attempts(int count) {
        return java.util.stream.IntStream.range(0, count).mapToObj(index -> attempt()).toList();
    }

    private static ModelUsagePort.Attempt attempt() {
        return new ModelUsagePort.Attempt(UUID.randomUUID(), "dashscope", "qwen3.7-text-embedding-flash",
                ModelUsagePort.Operation.EMBEDDING, ModelUsagePort.Purpose.SEARCH_QUERY, Instant.now(),
                ModelUsagePort.Outcome.SUCCEEDED, 120L, 3, 1024, 27L, null, 27L, "provider-123", null, null);
    }
}
