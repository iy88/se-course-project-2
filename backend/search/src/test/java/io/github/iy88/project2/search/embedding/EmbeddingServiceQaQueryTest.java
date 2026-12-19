package io.github.iy88.project2.search.embedding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class EmbeddingServiceQaQueryTest {
    private static final Instant NOW = Instant.parse("2026-12-11T01:00:00Z");
    private static final EmbeddingSettings SETTINGS = new EmbeddingSettings("dashscope", "model", 3, 100,
            "rag-chunks-gqa-", "gqa", "rag-chunks-gqa-gqa");
    private static final UUID ACTOR = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID ANSWER = UUID.fromString("22222222-2222-4222-8222-222222222222");

    @Test
    void queryForQaUsesQueryPurposeAnswerAssociationAdmissionAndBudget() {
        try (ExecutorService transport = Executors.newVirtualThreadPerTaskExecutor()) {
            var admission = new RecordingAdmission();
            var calls = new MemoryRepository();
            var budget = new RecordingBudget();
            var model = new RecordingModel(new TextEmbeddingModel.Result("req-1", 4L, 4L,
                    List.of(new TextEmbeddingModel.Item(0, new float[] {1, 2, 3}))));
            var service = new EmbeddingService(model, admission, calls, SETTINGS,
                    Clock.fixed(NOW, ZoneOffset.UTC), budget, transport);

            float[] vector = service.queryForQa("查询文本", ACTOR, ANSWER);

            assertThat(vector).containsExactly(1f, 2f, 3f);
            assertThat(model.requests).singleElement().satisfies(request -> {
                assertThat(request.textType()).isEqualTo(TextEmbeddingModel.TextType.QUERY);
                assertThat(request.texts()).containsExactly("查询文本");
            });
            assertThat(admission.acquires.get()).isOne();
            assertThat(admission.releases.get()).isOne();
            assertThat(budget.requests).singleElement().satisfies(request -> {
                assertThat(request.actor()).isEqualTo(ModelBudgetPort.Actor.account(ACTOR));
                assertThat(request.purpose()).isEqualTo(ModelUsagePort.Purpose.QA_QUERY);
                assertThat(request.operation()).isEqualTo(ModelUsagePort.Operation.EMBEDDING);
            });
            assertThat(calls.prepared).singleElement().satisfies(call -> {
                assertThat(call.purpose()).isEqualTo(ModelUsagePort.Purpose.QA_QUERY);
                assertThat(call.answerVersionId()).isEqualTo(ANSWER);
                assertThat(call.operation()).isEqualTo(ModelUsagePort.Operation.EMBEDDING);
            });
            assertThat(calls.sentConfirmations).hasSize(1);
            assertThat(calls.calls.values()).singleElement().satisfies(call -> {
                assertThat(call.outcome()).isEqualTo(ModelUsagePort.Outcome.SUCCEEDED);
                assertThat(call.answerVersionId()).isEqualTo(ANSWER);
                assertThat(call.sent()).isTrue();
            });
        }
    }

    @Test
    void repeatedQueryForTheSameAnswerAndTextIsNotSentTwice() {
        try (ExecutorService transport = Executors.newVirtualThreadPerTaskExecutor()) {
            var admission = new RecordingAdmission();
            var calls = new MemoryRepository();
            var budget = new RecordingBudget();
            var model = new RecordingModel(new TextEmbeddingModel.Result("req-1", 4L, 4L,
                    List.of(new TextEmbeddingModel.Item(0, new float[] {1, 2, 3}))));
            var service = new EmbeddingService(model, admission, calls, SETTINGS,
                    Clock.fixed(NOW, ZoneOffset.UTC), budget, transport);

            float[] first = service.queryForQa("查询文本", ACTOR, ANSWER);
            first[0] = 99f;
            float[] second = service.queryForQa("查询文本", ACTOR, ANSWER);
            service.queryForQa("查询文本", ACTOR, UUID.randomUUID());
            service.queryForQa("另一查询", ACTOR, ANSWER);

            assertThat(second).containsExactly(1f, 2f, 3f);
            assertThat(model.requests).hasSize(3);
            assertThat(admission.acquires.get()).isEqualTo(3);
            assertThat(calls.prepared).hasSize(3);
            assertThat(calls.prepared.getFirst().answerVersionId()).isEqualTo(ANSWER);
        }
    }

    @Test
    void queryForQaRejectsMissingInputAndDoesNotCacheFailures() {
        try (ExecutorService transport = Executors.newVirtualThreadPerTaskExecutor()) {
            var admission = new RecordingAdmission();
            var calls = new MemoryRepository();
            var budget = new RecordingBudget();
            var model = new RecordingModel(new TextEmbeddingModel.Result("req-1", 4L, 4L,
                    List.of(new TextEmbeddingModel.Item(0, new float[] {1, 2, 3}))));
            model.failure = new TextEmbeddingModel.CallFailure(true, false, "EMBEDDING_REJECTED", null,
                    null, null, null);
            var service = new EmbeddingService(model, admission, calls, SETTINGS,
                    Clock.fixed(NOW, ZoneOffset.UTC), budget, transport);

            assertThatThrownBy(() -> service.queryForQa(" ", ACTOR, ANSWER))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> service.queryForQa("查询", null, ANSWER))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> service.queryForQa("查询", ACTOR, null))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(model.requests).isEmpty();

            assertThatThrownBy(() -> service.queryForQa("查询", ACTOR, ANSWER))
                    .isInstanceOf(EmbeddingUnavailable.class);
            model.failure = null;
            assertThat(service.queryForQa("查询", ACTOR, ANSWER)).containsExactly(1f, 2f, 3f);
            assertThat(model.requests).hasSize(2);
            assertThat(calls.prepared).hasSize(2);
        }
    }

    private static final class RecordingAdmission implements EmbeddingAdmissionPort {
        private final AtomicInteger acquires = new AtomicInteger();
        private final AtomicInteger releases = new AtomicInteger();

        @Override
        public Admission acquire(UUID attemptId, long inputUnits) {
            acquires.incrementAndGet();
            return new Allocated(attemptId, NOW, NOW.plusSeconds(1), NOW.plusSeconds(2));
        }

        @Override
        public void release(UUID permitId) {
            releases.incrementAndGet();
        }
    }

    private static final class RecordingBudget implements ModelBudgetPort {
        private final List<AuthorizationRequest> requests = new ArrayList<>();

        @Override
        public Decision authorize(AuthorizationRequest request) {
            requests.add(request);
            Authorization authorization = new Authorization(request.attemptId(), BudgetMode.STUDENT_OR_TEACHER,
                    false, request.actor().accountId(), "price-test", UUID.randomUUID(), 1, 1, 1, null, null,
                    new BigDecimal("0.000004"), NOW, request.sendBefore());
            return new Authorized(authorization);
        }

        @Override
        public UsageRecord settle(Settlement settlement) {
            return new UsageRecord(settlement.attemptId(), UUID.randomUUID(), "SETTLED", BigDecimal.ZERO,
                    settlement.costPoints(), BigDecimal.ZERO, BudgetMode.STUDENT_OR_TEACHER, ACTOR, "price-test");
        }

        @Override
        public void release(UUID attemptId, ReleaseBasis basis) {
            // No reserved cost for successful query calls.
        }
    }

    private static final class RecordingModel implements TextEmbeddingModel {
        private final List<Request> requests = new ArrayList<>();
        private Result result;
        private CallFailure failure;

        private RecordingModel(Result result) {
            this.result = result;
        }

        @Override
        public Result embed(Request request) {
            requests.add(request);
            if (failure != null) {
                throw failure;
            }
            return result;
        }
    }

    private static final class MemoryRepository implements ModelCallRepository {
        private final List<ModelCall> prepared = new ArrayList<>();
        private final List<UUID> sentConfirmations = new ArrayList<>();
        private final Map<UUID, ModelCall> calls = new LinkedHashMap<>();

        @Override
        public void prepare(ModelCall call) {
            prepared.add(call);
            calls.put(call.callId(), call);
        }

        @Override
        public void confirmSent(UUID callId, Instant sentAt) {
            sentConfirmations.add(callId);
            ModelCall call = calls.get(callId);
            if (call != null) {
                calls.put(callId, new ModelCall(call.callId(), call.provider(), call.model(), call.operation(),
                        call.purpose(), call.startedAt(), call.outcome(), call.latencyMs(), call.inputCount(),
                        call.dimensions(), call.tokensIn(), call.tokensOut(), call.totalTokens(),
                        call.providerRequestId(), call.errorCode(), call.retryOfCallId(), call.requestKey(),
                        call.answerVersionId(), call.cacheHitInputTokens(), sentAt, call.endedAt()));
            }
        }

        @Override
        public void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
                Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
                String errorCode) {
            ModelCall original = calls.get(callId);
            if (original == null || original.outcome() != ModelUsagePort.Outcome.PREPARED) {
                return;
            }
            calls.put(callId, new ModelCall(original.callId(), original.provider(), original.model(),
                    original.operation(), original.purpose(), original.startedAt(), outcome, latencyMs,
                    original.inputCount(), dimensions, tokensIn, tokensOut, totalTokens, providerRequestId,
                    errorCode, original.retryOfCallId(), original.requestKey(), original.answerVersionId(), null,
                    original.sentAt(), finishedAt));
        }

        @Override
        public void notSent(UUID callId, Long latencyMs, String errorCode) {
            ModelCall original = calls.get(callId);
            if (original == null) {
                return;
            }
            calls.put(callId, new ModelCall(original.callId(), original.provider(), original.model(),
                    original.operation(), original.purpose(), original.startedAt(), original.outcome(), latencyMs,
                    original.inputCount(), original.dimensions(), null, null, null, null, errorCode,
                    original.retryOfCallId(), original.requestKey(), original.answerVersionId(), null, null,
                    original.endedAt()));
        }

        @Override
        public List<ModelCall> find(ModelUsagePort.Filter filter, int offset, int limit) {
            return List.copyOf(calls.values());
        }

        @Override
        public long count(ModelUsagePort.Filter filter) {
            return calls.size();
        }

        @Override
        public ModelUsagePort.UsageTotals totals(ModelUsagePort.Filter filter) {
            return new ModelUsagePort.UsageTotals(0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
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

        @Override
        public Optional<ModelCall> lastSentCall(String requestKey) {
            return calls.values().stream().filter(call -> call.sent())
                    .filter(call -> requestKey == null || requestKey.equals(call.requestKey()))
                    .max(Comparator.comparing(ModelCall::startedAt));
        }
    }
}
