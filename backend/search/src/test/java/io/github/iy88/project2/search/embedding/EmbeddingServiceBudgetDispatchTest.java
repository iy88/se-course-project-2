package io.github.iy88.project2.search.embedding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class EmbeddingServiceBudgetDispatchTest {
    private static final Instant NOW = Instant.parse("2026-12-11T01:00:00Z");
    private static final EmbeddingSettings SETTINGS = new EmbeddingSettings("dashscope", "model", 3, 120,
            "rag-chunks-gdispatch-", "gdispatch", "rag-chunks-gdispatch-gdispatch");
    private static final ModelBudgetPort.Actor STUDENT =
            ModelBudgetPort.Actor.account(UUID.fromString("11111111-1111-4111-8111-111111111111"));
    private static final UUID ATTEMPT = UUID.randomUUID();
    private static final UUID CALL = UUID.randomUUID();

    private final MutableClock clock = new MutableClock(NOW);
    private final DebitAdmission admission = new DebitAdmission(NOW.plusSeconds(1));
    private final MemoryRepository calls = new MemoryRepository();
    private final FakeBudget budget = new FakeBudget();
    private final FakeModel model = new FakeModel();

    @Test
    void preSendTimeoutCancelsTheQueuedTaskAndReleasesOnceWithoutUnknownOrRetryUsage() throws Exception {
        try (ControlledExecutor transport = new ControlledExecutor()) {
            var service = service(transport);
            Future<Throwable> result = callInBackground(() -> service.embed(ATTEMPT, CALL, null,
                    ModelUsagePort.Purpose.SEARCH_QUERY, TextEmbeddingModel.TextType.QUERY, List.of("查询"), STUDENT));
            assertThat(transport.awaitSubmitted()).isTrue();
            Throwable failure = result.get(5, TimeUnit.SECONDS);
            assertThat(failure).isInstanceOf(EmbeddingUnavailable.class)
                    .extracting(error -> ((EmbeddingUnavailable) error).code()).isEqualTo("EMBEDDING_TIMEOUT");
            // The cancelled task must not run the provider after the pre-send cancellation.
            transport.release();
            assertThat(model.calls.get()).isZero();
            assertThat(admission.releaseCalls.get()).isOne();
            assertThat(admission.debitedRequests.get()).isOne();
            assertThat(admission.debitRefunded.get()).isZero();
            assertThat(calls.entry(CALL).outcome()).isEqualTo(ModelUsagePort.Outcome.PREPARED);
            assertThat(calls.entry(CALL).errorCode()).isEqualTo("EMBEDDING_TIMEOUT");
            assertThat(budget.releases).hasSize(1);
            assertThat(budget.releases.getFirst().basis().reason()).isEqualTo("PRE_SEND_CANCELLED");
            assertThat(budget.settlements).isEmpty();

            // A later batch resend is a fresh call, not a retry of an undispatched attempt.
            model.result = result(new TextEmbeddingModel.Item(0, new float[] {1, 2, 3}));
            service.embedBatch(UUID.randomUUID(), ModelUsagePort.Purpose.COURSE_INDEX, List.of("正文"),
                    "sha256:batch", STUDENT);
            ModelCall resent = calls.entry(calls.prepared.getLast().callId());
            assertThat(resent.callId()).isNotEqualTo(CALL);
            assertThat(resent.retryOfCallId()).isNull();
        }
    }

    @Test
    void confirmationReturnCannotCrossDeadlineOrOutliveRedis() {
        try (ExecutorService transport = Executors.newVirtualThreadPerTaskExecutor()) {
            var service = service(transport);
            calls.confirmed = () -> clock.advance(Duration.ofSeconds(2));
            assertThatThrownBy(() -> service.embed(ATTEMPT, CALL, null, ModelUsagePort.Purpose.SEARCH_QUERY,
                    TextEmbeddingModel.TextType.QUERY, List.of("查询"), STUDENT))
                    .isInstanceOf(EmbeddingUnavailable.class).hasMessageContaining("EMBEDDING_SEND_WINDOW_EXPIRED");
            assertThat(model.calls.get()).isZero();
            assertThat(admission.releaseCalls.get()).isOne();
            assertThat(budget.releases).hasSize(1);
            assertThat(budget.settlements).isEmpty();
        }
    }

    @Test
    void permitLostDuringConfirmationPreventsTransport() throws Exception {
        calls.confirmed = () -> admission.valid = false;
        assertAdmissionRejected();
    }

    @Test
    void lostRedisPermitCannotDispatchEvenWhileTheLocalWindowIsOpen() throws Exception {
        admission.valid = false;
        assertAdmissionRejected();
    }

    private void assertAdmissionRejected() throws Exception {
        try (ExecutorService transport = Executors.newVirtualThreadPerTaskExecutor()) {
            var service = service(transport);
            assertThatThrownBy(() -> service.embed(ATTEMPT, CALL, null, ModelUsagePort.Purpose.SEARCH_QUERY,
                    TextEmbeddingModel.TextType.QUERY, List.of("查询"), STUDENT))
                    .isInstanceOf(EmbeddingUnavailable.class).hasMessageContaining("EMBEDDING_ADMISSION_UNAVAILABLE");
            assertThat(model.calls.get()).isZero();
            assertThat(admission.releaseCalls.get()).isOne();
            assertThat(budget.releases).hasSize(1);
            assertThat(budget.settlements).isEmpty();
        }
    }

    @Test
    void sendBeforeIsCheckedAtActualDispatchAndAnUndispatchedTaskIsNotSent() throws Exception {
        try (ControlledExecutor transport = new ControlledExecutor()) {
            var service = service(transport);
            Future<Throwable> result = callInBackground(() -> service.embed(ATTEMPT, CALL, null,
                    ModelUsagePort.Purpose.SEARCH_QUERY, TextEmbeddingModel.TextType.QUERY, List.of("查询"), STUDENT));
            assertThat(transport.awaitSubmitted()).isTrue();
            clock.advance(Duration.ofSeconds(2));
            transport.release();
            Throwable failure = result.get(5, TimeUnit.SECONDS);
            assertThat(failure).isInstanceOf(EmbeddingUnavailable.class)
                    .extracting(error -> ((EmbeddingUnavailable) error).code())
                    .isEqualTo("EMBEDDING_SEND_WINDOW_EXPIRED");
            assertThat(model.calls.get()).isZero();
            assertThat(admission.releaseCalls.get()).isOne();
            assertThat(calls.entry(CALL).outcome()).isEqualTo(ModelUsagePort.Outcome.PREPARED);
            assertThat(calls.entry(CALL).errorCode()).isEqualTo("EMBEDDING_SEND_WINDOW_EXPIRED");
            assertThat(budget.releases).hasSize(1);
            assertThat(budget.settlements).isEmpty();
        }
    }

    @Test
    void committedDispatchTimeoutStaysCountedAndARetryUsesADistinctCallId() throws Exception {
        try (ExecutorService transport = Executors.newVirtualThreadPerTaskExecutor()) {
            var service = service(transport);
            model.block = new CountDownLatch(1);
            model.entered = new CountDownLatch(1);
            Future<Throwable> result = callInBackground(() -> service.embedBatch(UUID.randomUUID(),
                    ModelUsagePort.Purpose.COURSE_INDEX, List.of("正文"), "sha256:batch", STUDENT));
            assertThat(model.entered.await(5, TimeUnit.SECONDS)).isTrue();
            Throwable failure = result.get(5, TimeUnit.SECONDS);
            assertThat(failure).isInstanceOf(EmbeddingUnavailable.class)
                    .extracting(error -> ((EmbeddingUnavailable) error).code()).isEqualTo("EMBEDDING_TIMEOUT");
            assertThat(model.calls.get()).isOne();
            ModelCall unknown = calls.entry(calls.prepared.getLast().callId());
            assertThat(unknown.outcome()).isEqualTo(ModelUsagePort.Outcome.UNKNOWN);
            assertThat(unknown.tokensIn()).isNull();
            assertThat(budget.settlements).isEmpty();
            assertThat(budget.releases).hasSize(1);
            // The dispatched provider task still owns the concurrency slot until it ends.
            assertThat(admission.releaseCalls.get()).isZero();
            model.block.countDown();
            waitForRelease();
            assertThat(admission.releaseCalls.get()).isOne();

            model.block = null;
            model.entered = null;
            model.result = result(new TextEmbeddingModel.Item(0, new float[] {1, 2, 3}));
            service.embedBatch(UUID.randomUUID(), ModelUsagePort.Purpose.COURSE_INDEX, List.of("正文"),
                    "sha256:batch", STUDENT);
            ModelCall resent = calls.entry(calls.prepared.getLast().callId());
            assertThat(resent.callId()).isNotEqualTo(unknown.callId());
            assertThat(resent.retryOfCallId()).isEqualTo(unknown.callId());
        }
    }

    @Test
    void localValidationFailureRetainsReportedUsageAndSettlesRealTokens() {
        try (ExecutorService transport = Executors.newVirtualThreadPerTaskExecutor()) {
            model.result = new TextEmbeddingModel.Result("request-bad", 9L, 10L,
                    List.of(new TextEmbeddingModel.Item(0, new float[] {1, 2})));
            var service = service(transport);
            assertThatThrownBy(() -> service.embed(ATTEMPT, CALL, null, ModelUsagePort.Purpose.SEARCH_QUERY,
                    TextEmbeddingModel.TextType.QUERY, List.of("查询"), STUDENT))
                    .isInstanceOf(EmbeddingUnavailable.class)
                    .hasMessageContaining("EMBEDDING_VECTOR_INVALID");
            ModelCall call = calls.entry(CALL);
            assertThat(call.outcome()).isEqualTo(ModelUsagePort.Outcome.FAILED);
            assertThat(call.tokensIn()).isEqualTo(9L);
            assertThat(call.totalTokens()).isEqualTo(10L);
            assertThat(call.providerRequestId()).isEqualTo("request-bad");
            assertThat(budget.settlements).hasSize(1);
            assertThat(budget.settlements.getFirst().usage().tokensIn()).isEqualTo(9L);
            assertThat(budget.settlements.getFirst().costPoints()).isEqualByComparingTo("0.000010");
            assertThat(budget.releases).isEmpty();
            assertThat(admission.releaseCalls.get()).isOne();
            assertThat(calls.prepared).hasSize(1);
        }
    }

    @Test
    void budgetDenialStopsBeforePrepareAndDispatchAndReleasesTheConcurrencySlotOnce() {
        try (ExecutorService transport = Executors.newVirtualThreadPerTaskExecutor()) {
            budget.denied = new ModelBudgetPort.Denied(ModelBudgetPort.DenialReason.BUDGET_EXCEEDED,
                    java.util.Set.of(ModelBudgetPort.WindowType.FIVE_HOUR), NOW.plusSeconds(60), 60L);
            var service = service(transport);
            assertThatThrownBy(() -> service.embed(ATTEMPT, CALL, null, ModelUsagePort.Purpose.SEARCH_QUERY,
                    TextEmbeddingModel.TextType.QUERY, List.of("查询"), STUDENT))
                    .isInstanceOf(ModelBudgetDeniedException.class);
            assertThat(calls.prepared).isEmpty();
            assertThat(model.calls.get()).isZero();
            assertThat(admission.releaseCalls.get()).isOne();
            assertThat(budget.authorizationRequests).singleElement().satisfies(request -> {
                assertThat(request.actor()).isEqualTo(STUDENT);
                assertThat(request.attemptId()).isEqualTo(CALL);
                assertThat(request.estimatedTokens()).isEqualTo(6L);
            });
        }
    }

    private EmbeddingService service(ExecutorService transport) {
        return new EmbeddingService(model, admission, calls, SETTINGS, clock, budget, transport);
    }

    private Future<Throwable> callInBackground(Runnable action) {
        var result = new java.util.concurrent.CompletableFuture<Throwable>();
        Thread.ofVirtual().start(() -> {
            try {
                action.run();
                result.complete(null);
            } catch (Throwable failure) {
                result.complete(failure);
            }
        });
        return result;
    }

    private void waitForRelease() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (admission.releaseCalls.get() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
    }

    private static TextEmbeddingModel.Result result(TextEmbeddingModel.Item... items) {
        return new TextEmbeddingModel.Result("request-ok", 1L, 1L, List.of(items));
    }

    private static final class FakeModel implements TextEmbeddingModel {
        final AtomicInteger calls = new AtomicInteger();
        Result result;
        volatile CountDownLatch entered;
        volatile CountDownLatch block;

        @Override
        public Result embed(Request request) {
            calls.incrementAndGet();
            if (entered != null) {
                entered.countDown();
            }
            CountDownLatch waiting = block;
            if (waiting != null) {
                boolean done = false;
                while (!done) {
                    try {
                        waiting.await();
                        done = true;
                    } catch (InterruptedException interrupted) {
                        Thread.interrupted();
                    }
                }
            }
            return result;
        }
    }

    private static final class DebitAdmission implements EmbeddingAdmissionPort {
        private boolean valid = true;
        private final Instant sendBefore;
        final AtomicInteger releaseCalls = new AtomicInteger();
        final AtomicInteger debitedRequests = new AtomicInteger();
        final AtomicInteger debitRefunded = new AtomicInteger();

        private DebitAdmission(Instant sendBefore) {
            this.sendBefore = sendBefore;
        }

        @Override
        public Admission acquire(UUID attemptId, long inputUnits) {
            debitedRequests.incrementAndGet();
            return new Allocated(attemptId, NOW, sendBefore, sendBefore.plusSeconds(1));
        }

        @Override
        public boolean verify(Allocated permit) {
            return valid;
        }

        @Override
        public void release(UUID permitId) {
            releaseCalls.incrementAndGet();
        }
    }

    private static final class FakeBudget implements ModelBudgetPort {
        final List<AuthorizationRequest> authorizationRequests = new ArrayList<>();
        final List<Settlement> settlements = new ArrayList<>();
        final List<Released> releases = new ArrayList<>();
        Denied denied;

        @Override
        public Decision authorize(AuthorizationRequest request) {
            authorizationRequests.add(request);
            if (denied != null) {
                return denied;
            }
            BigDecimal estimated = ModelCosting.estimateForInputUnits(request.estimatedTokens());
            Authorization authorization = new Authorization(request.attemptId(), BudgetMode.STUDENT_OR_TEACHER,
                    false, request.actor().accountId(), "price-test", UUID.randomUUID(), 1, 1, 1, null, null,
                    estimated, Instant.now(), request.sendBefore());
            return new Authorized(authorization);
        }

        @Override
        public UsageRecord settle(Settlement settlement) {
            settlements.add(settlement);
            return new UsageRecord(settlement.attemptId(), UUID.randomUUID(), "SETTLED", BigDecimal.ZERO,
                    settlement.costPoints(), BigDecimal.ZERO, BudgetMode.STUDENT_OR_TEACHER,
                    STUDENT.accountId(), "price-test");
        }

        @Override
        public void release(UUID attemptId, ReleaseBasis basis) {
            releases.add(new Released(attemptId, basis));
        }
    }

    private record Released(UUID attemptId, ModelBudgetPort.ReleaseBasis basis) { }

    private static final class MemoryRepository implements ModelCallRepository {
        final List<ModelCall> prepared = new ArrayList<>();
        private final Map<UUID, ModelCall> calls = new LinkedHashMap<>();

        private Runnable confirmed = () -> { };

        @Override
        public void confirmSent(UUID callId, java.time.Clock clock) {
            confirmed.run();
        }

        ModelCall entry(UUID callId) {
            return calls.get(callId);
        }

        ModelCall latest() {
            return calls.values().stream().max(Comparator.comparing(ModelCall::startedAt)
                    .thenComparing(ModelCall::callId)).orElseThrow();
        }

        @Override
        public void prepare(ModelCall call) {
            prepared.add(call);
            calls.put(call.callId(), call);
        }

        @Override
        public void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
                Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
                String errorCode) {
            update(callId, outcome, latencyMs, dimensions, tokensIn, tokensOut, totalTokens, providerRequestId,
                    errorCode);
        }

        @Override
        public void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
                Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
                String errorCode, BigDecimal actualCost) {
            update(callId, outcome, latencyMs, dimensions, tokensIn, tokensOut, totalTokens, providerRequestId,
                    errorCode);
        }

        private void update(UUID callId, ModelUsagePort.Outcome outcome, Long latencyMs, Integer dimensions,
                Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId, String errorCode) {
            ModelCall original = calls.get(callId);
            if (original == null || original.outcome() != ModelUsagePort.Outcome.PREPARED) {
                return;
            }
            calls.put(callId, new ModelCall(original.callId(), original.provider(), original.model(), original.operation(), original.purpose(), original.startedAt(), outcome, latencyMs, original.inputCount(), dimensions, tokensIn, tokensOut, totalTokens, providerRequestId, errorCode, original.retryOfCallId(), original.requestKey(), null, null, (outcome == ModelUsagePort.Outcome.PREPARED ? null : original.startedAt()), null));
        }

        @Override
        public void notSent(UUID callId, Long latencyMs, String errorCode) {
            ModelCall original = calls.get(callId);
            if (original == null || original.outcome() != ModelUsagePort.Outcome.PREPARED) {
                return;
            }
            calls.put(callId, new ModelCall(original.callId(), original.provider(), original.model(), original.operation(), original.purpose(), original.startedAt(), original.outcome(), latencyMs, original.inputCount(), null, null, null, null, null, errorCode, original.retryOfCallId(), original.requestKey(), null, null, (original.outcome() == ModelUsagePort.Outcome.PREPARED ? null : original.startedAt()), null));
        }

        @Override
        public Optional<ModelCall> lastSentCall(String requestKey) {
            return calls.values().stream()
                    .filter(call -> requestKey.equals(call.requestKey()))
                    .filter(call -> call.outcome() != ModelUsagePort.Outcome.PREPARED)
                    .max(Comparator.comparing(ModelCall::startedAt).thenComparing(ModelCall::callId));
        }

        @Override
        public List<ModelCall> find(ModelUsagePort.Filter filter, int offset, int limit) {
            return List.of();
        }

        @Override
        public long count(ModelUsagePort.Filter filter) {
            return 0;
        }

        @Override
        public ModelUsagePort.UsageTotals totals(ModelUsagePort.Filter filter) {
            return new ModelUsagePort.UsageTotals(0, 0, 0, 0, 0, 0, 0L, 0L, 0L, 0, 0L, 0L);
        }

        @Override
        public List<ModelUsagePort.ModelTotals> byModel(ModelUsagePort.Filter filter) {
            return List.of();
        }

        @Override
        public List<ModelUsagePort.DailyBucket> daily(ModelUsagePort.Filter filter) {
            return List.of();
        }

        @Override
        public Instant asOf() {
            return NOW;
        }
    }

    private static final class ControlledExecutor extends AbstractExecutorService {
        private final ExecutorService delegate = Executors.newSingleThreadExecutor();
        private final CountDownLatch submitted = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);

        @Override
        public void execute(Runnable command) {
            delegate.execute(() -> {
                submitted.countDown();
                try {
                    released.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                command.run();
            });
        }

        boolean awaitSubmitted() throws InterruptedException {
            return submitted.await(5, TimeUnit.SECONDS);
        }

        void release() {
            released.countDown();
        }

        @Override
        public void shutdown() {
            delegate.shutdown();
        }

        @Override
        public List<Runnable> shutdownNow() {
            return delegate.shutdownNow();
        }

        @Override
        public boolean isShutdown() {
            return delegate.isShutdown();
        }

        @Override
        public boolean isTerminated() {
            return delegate.isTerminated();
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
            return delegate.awaitTermination(timeout, unit);
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
