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
    void summaryUsesRepositoryAggregatesWithoutLoadingDetails() {
        var repository = new MemoryRepository(List.of());
        var asOf = TO.plusSeconds(5);
        var totals = usage(1, 2, 1, 1, 0, 1, 30, 10, 40, 1);
        var group = new ModelUsagePort.ModelTotals("provider", "model", totals);
        repository.asOf = asOf;
        repository.totals = totals;
        repository.byModel = List.of(group);

        var summary = new ModelUsageService(repository).summarize(filter(null));

        assertThat(summary.asOf()).isEqualTo(asOf);
        assertThat(summary.totals()).isEqualTo(totals);
        assertThat(summary.byModel()).containsExactly(group);
        assertThat(repository.reads).isEmpty();
    }

    @Test
    void dailySummaryUsesTheSameSummaryAndRepositoryBuckets() {
        var repository = new MemoryRepository(List.of());
        var totals = usage(0, 2, 1, 1, 0, 0, 27, 0, 27, 1);
        var group = new ModelUsagePort.ModelTotals("provider", "model", totals);
        var bucketTotals = usage(0, 1, 1, 0, 0, 0, 0, 0, 0, 1);
        var bucket = new ModelUsagePort.DailyBucket(TO, TO.plusSeconds(86_400), bucketTotals);
        repository.totals = totals;
        repository.byModel = List.of(group);
        repository.daily = List.of(bucket);
        ModelUsagePort.DailyAnalytics analytics = new ModelUsageService(repository);

        var result = analytics.summarizeWithDaily(filter(null));

        assertThat(result.summary().totals()).isEqualTo(totals);
        assertThat(result.summary().byModel()).containsExactly(group);
        assertThat(result.daily()).containsExactly(bucket);
        assertThat(result.daily().getFirst().totals().tokensIn()).isZero();
        assertThat(result.daily().getFirst().totals().unknownUsageCount()).isOne();
        assertThat(repository.reads).isEmpty();
        assertThat(repository.dailyCalls).isOne();
    }

    @Test
    void dailyWindowIsBoundedTo31DaysWithoutBoundingSummaryOrDetails() {
        var repository = new MemoryRepository(List.of());
        var service = new ModelUsageService(repository);
        ModelUsagePort.DailyAnalytics analytics = service;
        Instant start = Instant.parse("2026-12-01T00:00:00Z");
        Instant exactEnd = start.plus(ModelUsagePort.MAX_DAILY_WINDOW);
        var exact = new ModelUsagePort.Filter(start, exactEnd, null, null, null, null);
        var longer = new ModelUsagePort.Filter(start, exactEnd.plusNanos(1), null, null, null, null);

        analytics.summarizeWithDaily(exact);

        assertThatThrownBy(() -> analytics.summarizeWithDaily(longer))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(repository.dailyCalls).isOne();
        assertThat(service.summarize(longer).totals().tokensIn()).isZero();
        assertThat(service.read(longer, 1, 20).items()).isEmpty();
    }

    @Test
    void repositoryFailureDoesNotBecomeAnEmptySummary() {
        var repository = new MemoryRepository(List.of());
        repository.fail = true;
        var service = new ModelUsageService(repository);

        assertThatThrownBy(() -> service.summarize(filter(null)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ((ModelUsagePort.DailyAnalytics) service).summarizeWithDaily(filter(null)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void modelOnlyFilterMatchesEveryProviderWhilePairFilterIsExact() {
        var providerA = call("provider-a", "shared-model");
        var providerB = call("provider-b", "shared-model");
        var other = call("provider-b", "other-model");
        var repository = new MemoryRepository(List.of(providerA, providerB, other));
        var service = new ModelUsageService(repository);

        var modelOnly = new ModelUsagePort.Filter(FROM, TO, null, "shared-model", null, null);
        assertThat(service.read(modelOnly, 1, 20).total()).isEqualTo(2);
        assertThat(service.read(modelOnly, 1, 20).items())
                .extracting(ModelUsagePort.Attempt::provider)
                .containsExactlyInAnyOrder("provider-a", "provider-b");

        var pair = new ModelUsagePort.Filter(FROM, TO, "provider-b", "shared-model", null, null);
        assertThat(service.read(pair, 1, 20).total()).isOne();
        assertThat(service.read(pair, 1, 20).items().getFirst().provider()).isEqualTo("provider-b");
    }

    @Test
    void attemptReadsCarryCacheSendAndEndFacts() {
        Instant sent = FROM.plusSeconds(1);
        Instant ended = FROM.plusSeconds(2);
        var call = new ModelCall(UUID.randomUUID(), "provider", "model", ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_GENERATION, FROM, ModelUsagePort.Outcome.SUCCEEDED, 1000L, 1, null, 100L, 20L, 120L, "request", null, null, null, null, 40L, sent, ended);
        var service = new ModelUsageService(new MemoryRepository(List.of(call)));

        var attempt = service.read(filter(null), 1, 20).items().getFirst();

        assertThat(attempt.cacheHitInputTokens()).isEqualTo(40L);
        assertThat(attempt.sentAt()).isEqualTo(sent);
        assertThat(attempt.endedAt()).isEqualTo(ended);
        assertThat(attempt.sent()).isTrue();
    }

    private static ModelUsagePort.Filter filter(String model) {
        return new ModelUsagePort.Filter(FROM, TO, null, model, null, null);
    }

    private static ModelUsagePort.UsageTotals usage(long prepared, long sent, long succeeded, long failed,
            long unknownOutcome, long retried, long tokensIn, long tokensOut, long totalTokens,
            long unknownUsage) {
        return new ModelUsagePort.UsageTotals(prepared, sent, succeeded, failed, unknownOutcome, retried, tokensIn, tokensOut, totalTokens, unknownUsage, 0L, 0L);
    }

    private static ModelCall call(String model, ModelUsagePort.Outcome outcome, Instant startedAt, UUID retryOf,
            Long tokensIn, Long tokensOut, Long total) {
        return new ModelCall(UUID.randomUUID(), "provider", model, ModelUsagePort.Operation.EMBEDDING, ModelUsagePort.Purpose.SEARCH_QUERY, startedAt, outcome, 1L, 1, 3, tokensIn, tokensOut, total, "request", null, retryOf, null, null, null, (outcome == ModelUsagePort.Outcome.PREPARED ? null : startedAt), null);
    }

    private static ModelCall call(String provider, String model) {
        return new ModelCall(UUID.randomUUID(), provider, model, ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.SEARCH_QUERY, FROM, ModelUsagePort.Outcome.SUCCEEDED, 1L, 1, null, 10L, 2L, 12L, "request", null, null, null, null, null, FROM, null);
    }

    private static final class MemoryRepository implements ModelCallRepository {
        private final List<ModelCall> calls;
        private final List<Read> reads = new ArrayList<>();
        private boolean fail;
        private long totalOverride = -1;
        private Instant asOf = TO;
        private ModelUsagePort.UsageTotals totals = usage(0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        private List<ModelUsagePort.ModelTotals> byModel = List.of();
        private List<ModelUsagePort.DailyBucket> daily = List.of();
        private int dailyCalls;

        private MemoryRepository(List<ModelCall> calls) {
            this.calls = calls;
        }

        @Override
        public void confirmSent(java.util.UUID callId, java.time.Clock clock) {
            throw new UnsupportedOperationException();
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
        public long count(ModelUsagePort.Filter filter) {
            if (fail) {
                throw new IllegalStateException("read failed");
            }
            return totalOverride >= 0 ? totalOverride : filtered(filter).size();
        }

        @Override
        public ModelUsagePort.UsageTotals totals(ModelUsagePort.Filter filter) {
            if (fail) {
                throw new IllegalStateException("read failed");
            }
            return totals;
        }

        @Override
        public List<ModelUsagePort.ModelTotals> byModel(ModelUsagePort.Filter filter) {
            if (fail) {
                throw new IllegalStateException("read failed");
            }
            return byModel;
        }

        @Override
        public List<ModelUsagePort.DailyBucket> daily(ModelUsagePort.Filter filter) {
            if (fail) {
                throw new IllegalStateException("read failed");
            }
            dailyCalls++;
            return daily;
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
            return asOf;
        }

        private List<ModelCall> filtered(ModelUsagePort.Filter filter) {
            if (fail) {
                throw new IllegalStateException("read failed");
            }
            return calls.stream().filter(call -> !call.startedAt().isBefore(filter.from()))
                    .filter(call -> call.startedAt().isBefore(filter.to()))
                    .filter(call -> filter.provider() == null || filter.provider().equals(call.provider()))
                    .filter(call -> filter.model() == null || filter.model().equals(call.model()))
                    .filter(call -> filter.purpose() == null || filter.purpose() == call.purpose())
                    .filter(call -> filter.outcome() == null || filter.outcome() == call.outcome()).toList();
        }
    }

    private record Read(int offset, int limit) { }
}
