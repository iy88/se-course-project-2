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
import java.util.UUID;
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
        assertThat(admission.released).isTrue();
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
        assertThat(admission.released).isTrue();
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
        assertThat(admission.released).isTrue();
    }

    @Test
    void aDuplicatePreparedCallFailsBeforeSending() {
        repository.failPrepare = true;
        assertThatThrownBy(() -> service().embed(attempt, call, null, ModelUsagePort.Purpose.SEARCH_QUERY,
                TextEmbeddingModel.TextType.QUERY, List.of("查询")))
                .isInstanceOf(EmbeddingUnavailable.class).hasMessageContaining("EMBEDDING_PREPARE_FAILED");
        assertThat(model.lastRequest).isNull();
        assertThat(admission.released).isTrue();
    }

    private EmbeddingService service() {
        return new EmbeddingService(model, admission, repository, SETTINGS,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static final class FakeAdmission implements EmbeddingAdmissionPort {
        private Admission allocated = new Allocated(UUID.randomUUID(), NOW, NOW.plusSeconds(1),
                NOW.plusSeconds(2));
        private Denied denied;
        private boolean released;

        @Override
        public Admission acquire(UUID attemptId, long inputUnits) {
            if (denied != null) {
                return denied;
            }
            return allocated;
        }

        @Override
        public void release(UUID permitId) {
            released = true;
        }
    }

    private static final class FakeModel implements TextEmbeddingModel {
        private Result result;
        private CallFailure failure;
        private Request lastRequest;

        @Override
        public Result embed(Request request) {
            lastRequest = request;
            if (failure != null) {
                throw failure;
            }
            return result;
        }
    }

    private static final class RecordingRepository implements ModelCallRepository {
        private final List<ModelCall> prepared = new ArrayList<>();
        private ModelCall finished;
        private boolean notSent;
        private boolean failPrepare;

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
            finished = new ModelCall(original.callId(), original.provider(), original.model(),
                    original.operation(), original.purpose(), original.startedAt(), outcome, latencyMs,
                    original.inputCount(), dimensions, tokensIn, tokensOut, totalTokens, providerRequestId,
                    errorCode, original.retryOfCallId());
        }

        @Override
        public void notSent(UUID callId, Long latencyMs, String errorCode) {
            notSent = true;
        }

        @Override
        public List<ModelCall> find(ModelUsagePort.Filter filter, Position cursor, int limit) {
            return prepared;
        }

        @Override
        public List<ModelCall> all(ModelUsagePort.Filter filter) {
            return prepared;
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
