package io.github.iy88.project2.search.embedding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelUsageServiceTest {
    private static final Instant FROM = Instant.parse("2026-12-11T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-12T00:00:00Z");

    @Test
    void readsRequestedPagesDirectlyWithoutWalkingEarlierPages() {
        List<ModelCall> calls = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            calls.add(call("model-a", ModelUsagePort.Outcome.SUCCEEDED, FROM.plusSeconds(index), null,
                    10L, 0L, 10L));
        }
        var repository = new MemoryRepository(calls);
        var service = new ModelUsageService(repository);
        var filter = filter(null);

        var second = service.read(filter, 2, 2);
        assertThat(second.items()).hasSize(2);
        assertThat(second.items().getFirst().startedAt()).isEqualTo(FROM.plusSeconds(2));
        assertThat(second.items().getLast().startedAt()).isEqualTo(FROM.plusSeconds(1));
        assertThat(second.total()).isEqualTo(5);
        assertThat(second.hasNext()).isTrue();
        assertThat(repository.reads).containsExactly(new Read(2, 2));

        var third = service.read(filter, 3, 2);
        assertThat(third.items()).hasSize(1);
        assertThat(third.hasNext()).isFalse();
        assertThat(repository.reads).containsExactly(new Read(2, 2), new Read(4, 2));
        assertThat(service.summarize(filter).totals().sentCount()).isEqualTo(5);
    }

    @Test
    void boundedPagesRejectDeepOffsetsBeforeReading() {
        var repository = new MemoryRepository(List.of());
        var service = new ModelUsageService(repository);

        assertThat(service.read(filter(null), 501, 20).items()).isEmpty();
        assertThat(repository.reads).containsExactly(new Read(10_000, 20));

        repository.reads.clear();
        assertThatThrownBy(() -> service.read(filter(null), 502, 20))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.read(filter(null), Integer.MAX_VALUE, 100))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.read(filter(null), 0, 20))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.read(filter(null), 1, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(repository.reads).isEmpty();
    }

    @Test
    void hasNextStopsBeforeAPageBeyondTheOffsetBound() {
        var repository = new MemoryRepository(List.of());
        repository.totalOverride = 10_040;
        var service = new ModelUsageService(repository);

        var penultimate = service.read(filter(null), 500, 20);
        var lastAllowed = service.read(filter(null), 501, 20);

        assertThat(penultimate.hasNext()).isTrue();
        assertThat(lastAllowed.hasNext()).isFalse();
    }

    @Test
    void readsPastTheLastPageAsAnEmptyPageWithTheSameTotal() {
        var repository = new MemoryRepository(List.of(
                call("model-a", ModelUsagePort.Outcome.SUCCEEDED, FROM, null, 10L, 0L, 10L)));
        var service = new ModelUsageService(repository);

        var empty = service.read(filter(null), 4, 20);

        assertThat(empty.items()).isEmpty();
        assertThat(empty.total()).isOne();
        assertThat(empty.hasNext()).isFalse();
    }

    @Test
    void summarizesTheWholeWindowAndGroupsByProviderAndModel() {
        List<ModelCall> calls = List.of(
                callWith("provider-a", "model-x", ModelUsagePort.Outcome.PREPARED, FROM, null, null, null, null),
                callWith("provider-a", "model-x", ModelUsagePort.Outcome.SUCCEEDED, FROM.plusSeconds(1), null,
                        10L, 0L, 10L),
                callWith("provider-a", "model-x", ModelUsagePort.Outcome.FAILED, FROM.plusSeconds(2), null,
                        4L, null, 4L),
                callWith("provider-b", "model-y", ModelUsagePort.Outcome.UNKNOWN, FROM.plusSeconds(3), null,
                        null, null, null),
                callWith("provider-b", "model-y", ModelUsagePort.Outcome.SUCCEEDED, FROM.plusSeconds(4), null,
                        0L, null, 0L));
        var service = new ModelUsageService(new MemoryRepository(calls));
        var summary = service.summarize(filter(null));
        assertThat(summary.totals().preparedCount()).isEqualTo(1);
        assertThat(summary.totals().sentCount()).isEqualTo(4);
        assertThat(summary.totals().succeededCount()).isEqualTo(2);
        assertThat(summary.totals().failedCount()).isEqualTo(1);
        assertThat(summary.totals().unknownOutcomeCount()).isEqualTo(1);
        assertThat(summary.totals().retryCount()).isEqualTo(0);
        assertThat(summary.totals().knownTokensIn()).isEqualTo(14);
        assertThat(summary.totals().knownTotalTokens()).isEqualTo(14);
        assertThat(summary.totals().unknownUsageCount()).isEqualTo(1);
        assertThat(summary.byModel()).hasSize(2);
        assertThat(summary.byModel().getFirst().provider()).isEqualTo("provider-a");
        assertThat(summary.byModel().getFirst().totals().preparedCount()).isEqualTo(1);
        assertThat(summary.byModel().getLast().totals().unknownUsageCount()).isEqualTo(1);
    }

    @Test
    void summarizesTheSameFilteredCallsInClippedUtcDailyBuckets() {
        Instant from = TO.minusSeconds(60);
        Instant emptyDay = TO.plusSeconds(86_400);
        Instant lastDay = emptyDay.plusSeconds(86_400);
        Instant to = lastDay.plusSeconds(60);
        List<ModelCall> calls = List.of(
                call("other", ModelUsagePort.Outcome.SUCCEEDED, from, null, 1L, null, 1L),
                call("model", ModelUsagePort.Outcome.SUCCEEDED, from.minusNanos(1), null, 1L, null, 1L),
                call("model", ModelUsagePort.Outcome.SUCCEEDED, from, null, 0L, null, 0L),
                call("model", ModelUsagePort.Outcome.UNKNOWN, TO, null, null, null, null),
                call("model", ModelUsagePort.Outcome.PREPARED, lastDay, null, null, null, null),
                call("model", ModelUsagePort.Outcome.SUCCEEDED, to, null, 1L, null, 1L));
        ModelUsagePort.DailyAnalytics analytics = new ModelUsageService(new MemoryRepository(calls));
        var result = analytics.summarizeWithDaily(new ModelUsagePort.Filter(from, to, "model", null, null));

        assertThat(result.summary().asOf()).isEqualTo(TO);
        assertThat(result.summary().byModel()).extracting(ModelUsagePort.ModelTotals::model).containsExactly("model");
        assertThat(result.summary().totals().sentCount()).isEqualTo(2);
        assertThat(result.summary().totals().preparedCount()).isEqualTo(1);
        assertThat(result.daily()).extracting(ModelUsagePort.DailyBucket::bucketFrom)
                .containsExactly(from, TO, emptyDay, lastDay);
        assertThat(result.daily()).extracting(ModelUsagePort.DailyBucket::bucketTo)
                .containsExactly(TO, emptyDay, lastDay, to);
        assertThat(result.daily()).extracting(bucket -> bucket.totals().sentCount())
                .containsExactly(1L, 1L, 0L, 0L);
        assertThat(result.daily()).extracting(bucket -> bucket.totals().knownTotalTokens())
                .containsExactly(0L, null, null, null);
        assertThat(result.daily().get(1).totals().unknownUsageCount()).isEqualTo(1);
        assertThat(result.daily().getLast().totals().preparedCount()).isEqualTo(1);
        assertThat(result.daily().getLast().totals().unknownUsageCount()).isZero();
    }

    @Test
    void countsRetriesOnlyOnTheRealRetryCall() {
        UUID first = UUID.randomUUID();
        var retry = new ModelCall(UUID.randomUUID(), "provider", "model", ModelUsagePort.Operation.EMBEDDING,
                ModelUsagePort.Purpose.SEARCH_QUERY, FROM, ModelUsagePort.Outcome.SUCCEEDED, 1L, 1, 3,
                8L, null, 8L, "request", null, first);
        var service = new ModelUsageService(new MemoryRepository(List.of(
                callWith("provider", "model", ModelUsagePort.Outcome.FAILED, FROM, null, 2L, null, 2L), retry)));
        assertThat(service.summarize(filter(null)).totals().retryCount()).isEqualTo(1);
    }

    @Test
    void emptyWindowHasZeroCountsAndNullTokenTotals() {
        var summary = new ModelUsageService(new MemoryRepository(List.of())).summarize(filter(null));
        assertThat(summary.totals().sentCount()).isZero();
        assertThat(summary.totals().knownTokensIn()).isNull();
        assertThat(summary.totals().knownTokensOut()).isNull();
        assertThat(summary.totals().knownTotalTokens()).isNull();
        assertThat(summary.byModel()).isEmpty();
    }

    @Test
    void repositoryFailureDoesNotBecomeAnEmptySummary() {
        var repository = new MemoryRepository(List.of());
        repository.fail = true;
        assertThatThrownBy(() -> new ModelUsageService(repository).summarize(filter(null)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void outcomeFilterKeepsPreparedSeparate() {
        var service = new ModelUsageService(new MemoryRepository(List.of(
                callWith("provider", "model", ModelUsagePort.Outcome.PREPARED, FROM, null, null, null, null),
                callWith("provider", "model", ModelUsagePort.Outcome.SUCCEEDED, FROM, null, 1L, null, 1L))));
        var summary = service.summarize(new ModelUsagePort.Filter(FROM, TO, null, null,
                ModelUsagePort.Outcome.PREPARED));
        assertThat(summary.totals().preparedCount()).isEqualTo(1);
        assertThat(summary.totals().sentCount()).isZero();
    }

    private static ModelUsagePort.Filter filter(String model) {
        return new ModelUsagePort.Filter(FROM, TO, model, null, null);
    }

    private static ModelCall call(String model, ModelUsagePort.Outcome outcome, Instant startedAt, UUID retryOf,
            Long tokensIn, Long tokensOut, Long total) {
        return callWith("provider", model, outcome, startedAt, retryOf, tokensIn, tokensOut, total);
    }

    private static ModelCall callWith(String provider, String model, ModelUsagePort.Outcome outcome,
            Instant startedAt, UUID retryOf, Long tokensIn, Long tokensOut, Long total) {
        return new ModelCall(UUID.randomUUID(), provider, model, ModelUsagePort.Operation.EMBEDDING,
                ModelUsagePort.Purpose.SEARCH_QUERY, startedAt, outcome, 1L, 1, 3, tokensIn, tokensOut, total,
                "request", null, retryOf);
    }

    private static final class MemoryRepository implements ModelCallRepository {
        private final List<ModelCall> calls;
        private final List<Read> reads = new ArrayList<>();
        private boolean fail;
        private long totalOverride = -1;

        private MemoryRepository(List<ModelCall> calls) {
            this.calls = calls;
        }

        @Override
        public void prepare(ModelCall call) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
                Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
                String errorCode) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void notSent(UUID callId, Long latencyMs, String errorCode) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<ModelCall> find(ModelUsagePort.Filter filter, int offset, int limit) {
            reads.add(new Read(offset, limit));
            return filtered(filter).stream()
                    .sorted(Comparator.comparing(ModelCall::startedAt).reversed()
                            .thenComparing(call -> call.callId().toString(), Comparator.reverseOrder()))
                    .skip(offset).limit(limit).toList();
        }

        @Override
        public List<ModelCall> all(ModelUsagePort.Filter filter) {
            if (fail) {
                throw new IllegalStateException("read failed");
            }
            return filtered(filter);
        }

        @Override
        public long count(ModelUsagePort.Filter filter) {
            if (fail) {
                throw new IllegalStateException("read failed");
            }
            return totalOverride >= 0 ? totalOverride : filtered(filter).size();
        }

        @Override
        public Optional<ModelCall> lastSentCall(String requestKey) {
            return calls.stream().filter(call -> requestKey.equals(call.requestKey())
                            && call.outcome() != ModelUsagePort.Outcome.PREPARED)
                    .max(Comparator.comparing(ModelCall::startedAt)
                            .thenComparing(call -> call.callId().toString()));
        }

        @Override
        public Instant asOf() {
            return TO;
        }

        private List<ModelCall> filtered(ModelUsagePort.Filter filter) {
            if (fail) {
                throw new IllegalStateException("read failed");
            }
            return calls.stream().filter(call -> !call.startedAt().isBefore(filter.from()))
                    .filter(call -> call.startedAt().isBefore(filter.to()))
                    .filter(call -> filter.model() == null || filter.model().equals(call.model()))
                    .filter(call -> filter.purpose() == null || filter.purpose() == call.purpose())
                    .filter(call -> filter.outcome() == null || filter.outcome() == call.outcome()).toList();
        }
    }

    private record Read(int offset, int limit) { }
}
