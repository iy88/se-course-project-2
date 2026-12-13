package io.github.iy88.project2.modelusage;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.PaginationLimits;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class ModelUsageQueriesTest {
    private final ModelUsagePort port = mock(ModelUsagePort.class);
    private final ModelUsageQueries queries = new ModelUsageQueries(provider(port), new PaginationLimits(100));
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
    void pageWalksCursorAndSlices() {
        var first = attempt();
        var second = attempt();
        var third = attempt();
        when(port.read(filter, null, 4)).thenReturn(new ModelUsagePort.AttemptPage(List.of(first, second), 3,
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
    void unavailablePortReportsServiceUnavailable() {
        var unavailable = new ModelUsageQueries(provider(null), new PaginationLimits(100));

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
    private static ObjectProvider<ModelUsagePort> provider(ModelUsagePort value) {
        ObjectProvider<ModelUsagePort> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
