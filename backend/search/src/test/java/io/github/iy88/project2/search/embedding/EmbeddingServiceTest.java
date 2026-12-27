package io.github.iy88.project2.search.embedding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class EmbeddingServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-11T01:00:00Z");
    private static final EmbeddingSettings SETTINGS = new EmbeddingSettings("dashscope", "model", 3, 100,
            "rag-chunks-gtests-", "gtests", "rag-chunks-gtests-gtests");
    private final UUID attempt = UUID.randomUUID();
    private final UUID call = UUID.randomUUID();
    private final RecordingRepository repository = new RecordingRepository();
    private final FakeAdmission admission = new FakeAdmission();
    private final FakeModel model = new FakeModel();

    @Test
    void releasesPermitIfTheTransportRejectsTheTask() {
        try (var transport = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            transport.shutdown();
            var service = new EmbeddingService(model, admission, repository, SETTINGS,
                    Clock.fixed(NOW, ZoneOffset.UTC), StubEmbeddingBudget.INSTANCE, transport);
            assertThatThrownBy(() -> service.embed(attempt, call, null, ModelUsagePort.Purpose.SEARCH_QUERY,
                    TextEmbeddingModel.TextType.QUERY, List.of("查询")))
                    .isInstanceOf(EmbeddingUnavailable.class).hasMessageContaining("EMBEDDING_TRANSPORT_REJECTED");
            assertThat(repository.notSent).isTrue();
            assertThat(admission.released()).isTrue();
        }
    }

    @Test
    void sendsOneBatchAndKeepsProviderUsage() {
        model.result = new TextEmbeddingModel.Result("provider-1", 27L, 27L,
                List.of(new TextEmbeddingModel.Item(0, new float[] {1, 2, 3}),
                        new TextEmbeddingModel.Item(1, new float[] {4, 5, 6})));
        var service = service();
        var result = service.embed(attempt, call, null, ModelUsagePort.Purpose.COURSE_INDEX,
                TextEmbeddingModel.TextType.DOCUMENT, List.of("第一段", "第二段"));
        assertThat(result.promptTokens()).isEqualTo(27);
        assertThat(result.vectors()).hasSize(2);
        assertThat(repository.prepared).hasSize(1);
        assertThat(repository.prepared.getFirst().inputCount()).isEqualTo(2);
        assertThat(repository.finished.outcome()).isEqualTo(ModelUsagePort.Outcome.SUCCEEDED);
        assertThat(repository.finished.tokensIn()).isEqualTo(27);
        assertThat(admission.released()).isTrue();
    }

    @Test
    void keepsMissingPromptUsageUnknownButKeepsTotal() {
        model.result = new TextEmbeddingModel.Result("provider-2", null, 12L,
                List.of(new TextEmbeddingModel.Item(0, new float[] {1, 2, 3})));
        var result = service().embed(attempt, call, null, ModelUsagePort.Purpose.SEARCH_QUERY,
                TextEmbeddingModel.TextType.QUERY, List.of("查询"));
        assertThat(result.promptTokens()).isNull();
        assertThat(result.totalTokens()).isEqualTo(12);
        assertThat(repository.finished.tokensIn()).isNull();
        assertThat(repository.finished.totalTokens()).isEqualTo(12);
    }

    @Test
    void keepsNoUsageAsNull() {
        model.result = new TextEmbeddingModel.Result("provider-3", null, null,
                List.of(new TextEmbeddingModel.Item(0, new float[] {1, 2, 3})));
        service().embed(attempt, call, null, ModelUsagePort.Purpose.SEARCH_QUERY,
                TextEmbeddingModel.TextType.QUERY, List.of("查询"));
        assertThat(repository.finished.totalTokens()).isNull();
        assertThat(repository.finished.tokensIn()).isNull();
    }

    @Test
    void rejectsWrongDimensionsAfterKeepingReportedUsage() {
        model.result = new TextEmbeddingModel.Result("provider-4", 9L, 10L,
                List.of(new TextEmbeddingModel.Item(0, new float[] {1, 2})));
        assertThatThrownBy(() -> service().embed(attempt, call, null, ModelUsagePort.Purpose.SEARCH_QUERY,
                TextEmbeddingModel.TextType.QUERY, List.of("查询")))
                .isInstanceOf(EmbeddingUnavailable.class).hasMessageContaining("EMBEDDING_VECTOR_INVALID");
        assertThat(repository.finished.outcome()).isEqualTo(ModelUsagePort.Outcome.FAILED);
        assertThat(repository.finished.tokensIn()).isEqualTo(9);
        assertThat(repository.finished.totalTokens()).isEqualTo(10);
        assertThat(repository.finished.providerRequestId()).isEqualTo("provider-4");
        assertThat(admission.released()).isTrue();
    }

    @Test
    void recordsAProviderFailureWithUsage() {
        model.failure = new TextEmbeddingModel.CallFailure(true, false, "EMBEDDING_REJECTED",
                "provider-5", 4L, 5L, null);
        assertThatThrownBy(() -> service().embed(attempt, call, null, ModelUsagePort.Purpose.SEARCH_QUERY,
                TextEmbeddingModel.TextType.QUERY, List.of("查询")))
                .isInstanceOf(EmbeddingUnavailable.class);
        assertThat(repository.finished.outcome()).isEqualTo(ModelUsagePort.Outcome.FAILED);
        assertThat(repository.finished.tokensIn()).isEqualTo(4);
        assertThat(repository.finished.providerRequestId()).isEqualTo("provider-5");
    }

    @Test
    void doesNotMarkAnUnsentAttemptAsSent() {
        model.failure = new TextEmbeddingModel.CallFailure(false, false, "EMBEDDING_AUTHENTICATION",
                null, null, null, null);
        assertThatThrownBy(() -> service().embed(attempt, call, null, ModelUsagePort.Purpose.SEARCH_QUERY,
                TextEmbeddingModel.TextType.QUERY, List.of("查询")))
                .isInstanceOf(EmbeddingUnavailable.class);
        assertThat(repository.finished).isNull();
        assertThat(repository.notSent).isTrue();
        assertThat(repository.prepared.getFirst().outcome()).isEqualTo(ModelUsagePort.Outcome.PREPARED);
    }

    @Test
    void admissionDenialDoesNotPrepareOrSend() {
        admission.denied = new EmbeddingAdmissionPort.Denied(
                EmbeddingAdmissionPort.Reason.INPUT_BUDGET, NOW.plusSeconds(10));
        assertThatThrownBy(() -> service().embed(attempt, call, null, ModelUsagePort.Purpose.SEARCH_QUERY,
                TextEmbeddingModel.TextType.QUERY, List.of("查询")))
                .isInstanceOf(EmbeddingUnavailable.class)
                .hasMessageContaining("EMBEDDING_ADMISSION_INPUT_BUDGET");
        assertThat(repository.prepared).isEmpty();
        assertThat(model.lastRequest).isNull();
    }

    @Test
    void anExpiredSendWindowDoesNotPrepareOrSend() {
        admission.allocated = new EmbeddingAdmissionPort.Allocated(attempt, NOW.minusSeconds(2),
                NOW.minusSeconds(1), NOW.plusSeconds(1));
        assertThatThrownBy(() -> service().embed(attempt, call, null, ModelUsagePort.Purpose.SEARCH_QUERY,
                TextEmbeddingModel.TextType.QUERY, List.of("查询")))
                .isInstanceOf(EmbeddingUnavailable.class)
                .hasMessageContaining("EMBEDDING_SEND_WINDOW_EXPIRED");
        assertThat(repository.prepared).isEmpty();
        assertThat(model.lastRequest).isNull();
        assertThat(admission.released()).isTrue();
    }

    @Test
    void aDuplicatePreparedCallFailsBeforeSending() {
        repository.failPrepare = true;
        assertThatThrownBy(() -> service().embed(attempt, call, null, ModelUsagePort.Purpose.SEARCH_QUERY,
                TextEmbeddingModel.TextType.QUERY, List.of("查询")))
                .isInstanceOf(EmbeddingUnavailable.class).hasMessageContaining("EMBEDDING_PREPARE_FAILED");
        assertThat(model.lastRequest).isNull();
        assertThat(admission.released()).isTrue();
    }

    @Test
    void aTimeoutKeepsThePermitUntilTheModelTaskHasEnded() throws Exception {
        model.blockUntil = new CountDownLatch(1);
        var outcome = new CompletableFuture<Throwable>();
        var caller = calling(outcome, SETTINGS);
        caller.start();

        assertThat(outcome.get(5, TimeUnit.SECONDS)).isInstanceOf(EmbeddingUnavailable.class);
        // The caller gave up, but the request to the provider is still running.
        assertThat(admission.released()).isFalse();
        assertThat(repository.finished.outcome()).isEqualTo(ModelUsagePort.Outcome.UNKNOWN);
        model.blockUntil.countDown();
        assertThat(admission.awaitRelease(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void anInterruptedCallerStopsTheModelTaskBeforeThePermitIsReleased() throws Exception {
        model.entered = new CountDownLatch(1);
        model.blockUntil = new CountDownLatch(1);
        var outcome = new CompletableFuture<Throwable>();
        var settings = new EmbeddingSettings(SETTINGS.provider(), SETTINGS.model(), SETTINGS.dimensions(),
                15_000, SETTINGS.indexPrefix(), SETTINGS.generation(), SETTINGS.indexName());
        var caller = calling(outcome, settings);
        caller.start();
        try {
            assertThat(model.entered.await(5, TimeUnit.SECONDS)).isTrue();
            caller.interrupt();
            assertThat(outcome.get(5, TimeUnit.SECONDS)).isInstanceOf(EmbeddingUnavailable.class)
                    .extracting(failure -> ((EmbeddingUnavailable) failure).code()).isEqualTo("EMBEDDING_INTERRUPTED");
            assertThat(model.interrupted.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(admission.released()).isFalse();
        } finally {
            model.blockUntil.countDown();
        }
        assertThat(admission.awaitRelease(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void aResentBatchIsRecordedAsTheRetryOfTheCallThatFailed() {
        model.failure = new TextEmbeddingModel.CallFailure(true, false, "EMBEDDING_PROVIDER_FAILURE", null, null,
                null, null);
        assertThatThrownBy(() -> service().embedBatch(attempt, ModelUsagePort.Purpose.COURSE_INDEX, List.of("正文"),
                "sha256:batch")).isInstanceOf(EmbeddingUnavailable.class);
        UUID failed = repository.prepared.getFirst().callId();
        model.failure = null;
        model.result = new TextEmbeddingModel.Result("provider-1", 1L, 1L,
                List.of(new TextEmbeddingModel.Item(0, new float[] {1, 2, 3})));

        service().embedBatch(attempt, ModelUsagePort.Purpose.COURSE_INDEX, List.of("正文"), "sha256:batch");

        assertThat(repository.prepared.getLast().requestKey()).isEqualTo("sha256:batch");
        assertThat(repository.prepared.getLast().retryOfCallId()).isEqualTo(failed);
        assertThat(repository.prepared.getLast().outcome()).isEqualTo(ModelUsagePort.Outcome.PREPARED);
    }

    @Test
    void aResentBatchAfterAnUnknownResultIsRecordedAsItsRetry() {
        var blocked = new CountDownLatch(1);
        model.blockUntil = blocked;
        assertThatThrownBy(() -> service().embedBatch(attempt, ModelUsagePort.Purpose.COURSE_INDEX, List.of("正文"),
                "sha256:batch")).isInstanceOf(EmbeddingUnavailable.class);
        UUID unknown = repository.prepared.getFirst().callId();
        assertThat(repository.finished.outcome()).isEqualTo(ModelUsagePort.Outcome.UNKNOWN);
        model.blockUntil = null;
        model.result = new TextEmbeddingModel.Result("provider-1", 1L, 1L,
                List.of(new TextEmbeddingModel.Item(0, new float[] {1, 2, 3})));

        service().embedBatch(attempt, ModelUsagePort.Purpose.COURSE_INDEX, List.of("正文"), "sha256:batch");

        assertThat(repository.prepared.getLast().retryOfCallId()).isEqualTo(unknown);
        blocked.countDown();
    }

    @Test
    void aResentBatchAfterASuccessIsANewCallAndNotARetry() {
        model.result = new TextEmbeddingModel.Result("provider-1", 1L, 1L,
                List.of(new TextEmbeddingModel.Item(0, new float[] {1, 2, 3})));
        service().embedBatch(attempt, ModelUsagePort.Purpose.COURSE_INDEX, List.of("正文"), "sha256:batch");

        service().embedBatch(attempt, ModelUsagePort.Purpose.COURSE_INDEX, List.of("正文"), "sha256:batch");

        assertThat(repository.prepared.getFirst().retryOfCallId()).isNull();
        assertThat(repository.prepared.getLast().retryOfCallId()).isNull();
        assertThat(model.lastRequest.textType()).isEqualTo(TextEmbeddingModel.TextType.DOCUMENT);
    }

    private Thread calling(CompletableFuture<Throwable> outcome, EmbeddingSettings settings) {
        var service = new EmbeddingService(model, admission, repository, settings,
                Clock.fixed(NOW, ZoneOffset.UTC), StubEmbeddingBudget.INSTANCE);
        return new Thread(() -> {
            try {
                service.embed(attempt, call, null, ModelUsagePort.Purpose.COURSE_INDEX,
                        TextEmbeddingModel.TextType.DOCUMENT, List.of("正文"));
            } catch (RuntimeException failure) {
                outcome.complete(failure);
            }
        });
    }

    private EmbeddingService service() {
        return new EmbeddingService(model, admission, repository, SETTINGS,
                Clock.fixed(NOW, ZoneOffset.UTC), StubEmbeddingBudget.INSTANCE);
    }

    private static final class FakeAdmission implements EmbeddingAdmissionPort {
        private Admission allocated = new Allocated(UUID.randomUUID(), NOW, NOW.plusSeconds(1),
                NOW.plusSeconds(2));
        private final CountDownLatch released = new CountDownLatch(1);
        private Denied denied;

        boolean released() {
            return released.getCount() == 0;
        }

        boolean awaitRelease(long timeout, TimeUnit unit) throws InterruptedException {
            return released.await(timeout, unit);
        }

        @Override
        public Admission acquire(UUID attemptId, long inputUnits) {
            if (denied != null) {
                return denied;
            }
            return allocated;
        }

        @Override
        public boolean verify(Allocated permit) {
            return true;
        }

        @Override
        public void release(UUID permitId) {
            released.countDown();
        }
    }

    private static final class FakeModel implements TextEmbeddingModel {
        private Result result;
        private CallFailure failure;
        private Request lastRequest;
        private CountDownLatch entered;
        private CountDownLatch blockUntil;
        private final CountDownLatch interrupted = new CountDownLatch(1);

        @Override
        public Result embed(Request request) {
            lastRequest = request;
            if (entered != null) {
                entered.countDown();
            }
            if (blockUntil != null) {
                awaitRelease();
                if (interrupted.getCount() == 0) {
                    throw new IllegalStateException("model task interrupted");
                }
            }
            if (failure != null) {
                throw failure;
            }
            return result;
        }

        /** Hold the provider task open after cancellation until the test permits cleanup. */
        private void awaitRelease() {
            boolean waiting = true;
            while (waiting) {
                try {
                    blockUntil.await();
                    waiting = false;
                } catch (InterruptedException interrupted) {
                    this.interrupted.countDown();
                }
            }
        }
    }

    private static final class RecordingRepository implements ModelCallRepository {
        private final List<ModelCall> prepared = new ArrayList<>();
        private ModelCall finished;
        private boolean notSent;
        private boolean failPrepare;

        @Override
        public void confirmSent(java.util.UUID callId, java.time.Clock clock) {
            if (prepared.stream().noneMatch(c -> c.callId().equals(callId))) {
                throw new AssertionError("unprepared model call");
            }
        }

        @Override
        public void prepare(ModelCall call) {
            if (failPrepare) {
                throw new IllegalStateException("duplicate");
            }
            prepared.add(call);
        }

        @Override
        public void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
                Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
                String errorCode) {
            var original = prepared.getLast();
            finished = new ModelCall(original.callId(), original.provider(), original.model(), original.operation(), original.purpose(), original.startedAt(), outcome, latencyMs, original.inputCount(), dimensions, tokensIn, tokensOut, totalTokens, providerRequestId, errorCode, original.retryOfCallId(), original.requestKey(), null, null, (outcome == ModelUsagePort.Outcome.PREPARED ? null : original.startedAt()), null);
        }

        @Override
        public void notSent(UUID callId, Long latencyMs, String errorCode) {
            notSent = true;
        }

        @Override
        public Optional<ModelCall> lastSentCall(String requestKey) {
            return Optional.ofNullable(finished).filter(call -> requestKey.equals(call.requestKey()));
        }

        @Override
        public List<ModelCall> find(ModelUsagePort.Filter filter, int offset, int limit) {
            return prepared;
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
        public long count(ModelUsagePort.Filter filter) {
            return prepared.size();
        }

        @Override
        public Instant asOf() {
            return NOW;
        }
    }
}
