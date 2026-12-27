package io.github.iy88.project2.search.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts.ActiveCourseIdentity;
import io.github.iy88.project2.contracts.course.CoursePorts.IndexSection;
import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import io.github.iy88.project2.search.embedding.ModelCall;
import io.github.iy88.project2.search.embedding.ModelCallRepository;
import io.github.iy88.project2.search.embedding.StubEmbeddingBudget;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class IndexExecutorBatchRetryTest {
    private static final Instant NOW = Instant.parse("2026-12-11T01:00:00Z");
    private static final EmbeddingSettings SETTINGS = new EmbeddingSettings("dashscope", "model", 3, 10_000,
            "rag-chunks-gtest-", "gtest", "rag-chunks-gtest-gtest");
    // One metadata, outline and body document per section: three batches of 18, 18 and 5 documents.
    private static final int SECTIONS = 20;
    private static final int DOCUMENTS = 1 + 2 * SECTIONS;

    private final IndexExecutionStore store = mock(IndexExecutionStore.class);
    private final IndexGenerationStore generations = mock(IndexGenerationStore.class);
    private final ProjectionWriter writer = mock(ProjectionWriter.class);
    private final MemorySnapshots snapshots = new MemorySnapshots();
    private final MemoryCalls calls = new MemoryCalls();
    private final BatchModel model = new BatchModel();
    private final IndexAttempt attempt = new IndexAttempt(PublicationPort.Kind.COURSE, UUID.randomUUID(),
            UUID.randomUUID(), 1, 1, "sha256:input", null, null, null, "RUNNING", null, null, null, null, null, null,
            null, null, null);
    private final IndexExecutionStore.Claim claim = new IndexExecutionStore.Claim(attempt, UUID.randomUUID());

    @Test
    void aRetryResendsOnlyTheBatchesThatWereNotSavedAndLinksTheFailedCall() {
        IndexExecutor executor = executor();
        // The provider confirms a failure of the second batch; the third one is never sent.
        executor.execute(claim);
        verify(store).markRetryable(eq(claim), eq("EMBEDDING_PROVIDER_FAILURE"), any());
        assertThat(model.calls).isEqualTo(2);

        executor.execute(claim);

        verify(store).markVerified(eq(claim),
                argThat(verification -> verification.expectedDocumentCount() == DOCUMENTS), eq(DOCUMENTS));
        // The first batch is read from the snapshot, so only the second and the third batch are sent.
        assertThat(model.calls).isEqualTo(4);
        List<ModelCall> linked = calls.sent().stream().filter(call -> call.retryOfCallId() != null).toList();
        assertThat(linked).hasSize(1);
        assertThat(linked.getFirst().outcome()).isEqualTo(ModelUsagePort.Outcome.SUCCEEDED);
        assertThat(calls.sent()).filteredOn(call -> call.outcome() == ModelUsagePort.Outcome.FAILED)
                .singleElement().satisfies(failed -> assertThat(linked.getFirst().retryOfCallId())
                        .isEqualTo(failed.callId()));
        assertThat(calls.sent()).hasSize(4);
        assertThat(calls.sent()).filteredOn(call -> call.outcome() == ModelUsagePort.Outcome.SUCCEEDED).hasSize(3);
        assertThat(calls.sent()).filteredOn(call -> call.outcome() == ModelUsagePort.Outcome.FAILED).hasSize(1);
    }

    private IndexExecutor executor() {
        CoursePorts courses = mock(CoursePorts.class);
        when(courses.frozenForIndex(any())).thenReturn(new CoursePorts.FrozenCourse(
                new ActiveCourseIdentity(attempt.subjectId(), attempt.candidateId(), 1), "课程", "简介", 1,
                "sha256:input", null, IntStream.range(0, SECTIONS).mapToObj(index -> new IndexSection(
                        UUID.randomUUID(), "章" + index, UUID.randomUUID(), "节" + index, "正文 " + index)).toList()));
        EmbeddingAdmissionPort admission = mock(EmbeddingAdmissionPort.class);
        when(admission.verify(any())).thenReturn(true);
        when(admission.acquire(any(), org.mockito.ArgumentMatchers.anyLong())).thenReturn(
                new EmbeddingAdmissionPort.Allocated(UUID.randomUUID(), NOW, NOW.plusMillis(1_000),
                        NOW.plusMillis(2_000)));
        var embeddings = new EmbeddingService(model, admission, calls, SETTINGS,
                Clock.fixed(NOW, ZoneOffset.UTC), StubEmbeddingBudget.INSTANCE);
        when(generations.ensure(any())).thenReturn(new IndexGeneration("gtest", "model", 3, SETTINGS.indexName(),
                "ACTIVE"));
        when(store.isCurrentRecovery(any())).thenReturn(true);
        when(store.beginProjection(eq(claim), anyString())).thenReturn(true);
        when(store.saveBatch(eq(claim), any())).thenAnswer(call -> {
            Runnable save = call.getArgument(1);
            save.run();
            return true;
        });
        when(writer.write(any(), anyString(), anyString(), anyInt(), anyString(), anyList(), anyList(), any()))
                .thenAnswer(invocation -> {
                    List<IndexDocument> documents = invocation.getArgument(5);
                    return new SearchProjection.Manifest(documents.size(),
                            IndexDocumentBuilder.digest(documents), documents.size());
                });
        return new IndexExecutor(courses, mock(MaterialPorts.class), embeddings, generations, snapshots, writer, store);
    }

    /** Keeps what was saved per chunk, as the PostgreSQL snapshot does. */
    private static final class MemorySnapshots extends SnapshotStore {
        private final Map<String, SnapshotInput> saved = new HashMap<>();
        private final Map<String, float[]> vectors = new HashMap<>();

        private MemorySnapshots() {
            super(null);
        }

        @Override
        public Optional<List<float[]>> find(IndexAttempt attempt, String generation, String inputDigest,
                List<SnapshotInput> expected) {
            List<float[]> found = new ArrayList<>();
            for (SnapshotInput input : expected) {
                SnapshotInput stored = saved.get(input.chunkKey());
                if (stored == null || !stored.text().equals(input.text())) {
                    return Optional.empty();
                }
                found.add(vectors.get(input.chunkKey()));
            }
            return Optional.of(found);
        }

        @Override
        public void save(IndexAttempt attempt, String generation, String modelId, int dimensions,
                List<SnapshotInput> batch, List<float[]> embedded) {
            for (int index = 0; index < batch.size(); index++) {
                saved.put(batch.get(index).chunkKey(), batch.get(index));
                vectors.put(batch.get(index).chunkKey(), embedded.get(index));
            }
        }
    }

    private static final class MemoryCalls implements ModelCallRepository {
        private final Map<UUID, ModelCall> calls = new LinkedHashMap<>();

        List<ModelCall> sent() {
            return calls.values().stream().filter(call -> call.outcome() != ModelUsagePort.Outcome.PREPARED)
                    .toList();
        }

        @Override
        public void confirmSent(java.util.UUID callId, java.time.Clock clock) {
            if (!calls.containsKey(callId)) {
                throw new AssertionError("unprepared model call");
            }
        }

        @Override
        public void prepare(ModelCall call) {
            calls.put(call.callId(), call);
        }

        @Override
        public void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
                Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
                String errorCode) {
            ModelCall call = calls.get(callId);
            calls.put(callId, new ModelCall(call.callId(), call.provider(), call.model(), call.operation(), call.purpose(), call.startedAt(), outcome, latencyMs, call.inputCount(), dimensions, tokensIn, tokensOut, totalTokens, providerRequestId, errorCode, call.retryOfCallId(), call.requestKey(), null, null, (outcome == ModelUsagePort.Outcome.PREPARED ? null : call.startedAt()), null));
        }

        @Override
        public void notSent(UUID callId, Long latencyMs, String errorCode) {
            // The call stays prepared: it was not sent.
        }

        @Override
        public Optional<ModelCall> lastSentCall(String requestKey) {
            return calls.values().stream().filter(call -> requestKey.equals(call.requestKey())
                    && call.outcome() != ModelUsagePort.Outcome.PREPARED)
                    .max(Comparator.comparing(ModelCall::startedAt)
                            .thenComparing(call -> call.callId().toString()));
        }

        @Override
        public List<ModelCall> find(ModelUsagePort.Filter filter, int offset, int limit) {
            return List.of();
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
            return calls.values().stream().filter(call -> !call.startedAt().isBefore(filter.from())
                    && call.startedAt().isBefore(filter.to())).count();
        }

        @Override
        public Instant asOf() {
            return NOW;
        }
    }

    /** Fails the second request the way a provider reports a failure. */
    private static final class BatchModel implements TextEmbeddingModel {
        private int calls;

        @Override
        public Result embed(Request request) {
            calls++;
            if (calls == 2) {
                throw new CallFailure(true, false, "EMBEDDING_PROVIDER_FAILURE", null, null, null, null);
            }
            return new Result("request-" + calls, 1L, 1L, IntStream.range(0, request.texts().size())
                    .mapToObj(index -> new Item(index, new float[] {1, 0, 0})).toList());
        }
    }
}
