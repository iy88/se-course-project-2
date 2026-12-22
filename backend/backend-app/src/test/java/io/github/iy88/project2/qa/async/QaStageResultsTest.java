package io.github.iy88.project2.qa.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort.CandidateRef;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationStageResultCodec;
import io.github.iy88.project2.qa.generation.GenerationStageResultCodec.QueryEmbedding;
import io.github.iy88.project2.qa.generation.GenerationStageResultCodec.Rerank;
import io.github.iy88.project2.qa.generation.GenerationStageResultCodec.Score;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity.TaskState;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import io.github.iy88.project2.qa.rag.RagException;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.rag.RetrievalPlan;
import io.github.iy88.project2.qa.rag.RetrievalTarget;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

class QaStageResultsTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final QaGenerationOptions.Resolved DEFAULT_OPTIONS = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.providerDefaultOnly());

    private final QaGenerationModelStageRepository stageStore =
            mock(QaGenerationModelStageRepository.class);
    private final QaStageResults results = new QaStageResults(stageStore);
    private final GenerationStageResultCodec codec = new GenerationStageResultCodec();
    private final UUID generationId = UUID.randomUUID();
    private final QaStageClaim claim = claim(generationId);

    @Test
    void loadEmbeddingReturnsPersistedVectorAndQueriesSucceededEmbeddingResult() {
        String fingerprint = "embedding-fp";
        String payload = codec.encodeEmbedding(
                new QueryEmbedding(fingerprint, new float[] {0.25f, -0.5f}, List.of(), null, null));
        storeResult(GenerationStage.QUERY_EMBEDDING,
                succeeded(GenerationStage.QUERY_EMBEDDING, fingerprint, payload));

        QaStageResults.PersistedEmbedding loaded = results.loadEmbedding(claim);

        assertThat(loaded.fingerprint()).isEqualTo(fingerprint);
        assertThat(loaded.vector()).containsExactly(0.25f, -0.5f);
        verify(stageStore).findFirstByGenerationIdAndStageAndTaskStateOrderByStageRevisionDesc(
                generationId, GenerationStage.QUERY_EMBEDDING, TaskState.SUCCEEDED);
    }

    @Test
    void loadEmbeddingReportsMissingSucceededResult() {
        storeResult(GenerationStage.QUERY_EMBEDDING, null);

        assertFailure(() -> results.loadEmbedding(claim), QaModelStageWorker.RESULT_MISSING,
                false);
    }

    @Test
    void loadEmbeddingMapsNullMalformedAndWrongStagePayloadsToMissingResult() {
        String fingerprint = "embedding-fp";
        storeResult(GenerationStage.QUERY_EMBEDDING,
                succeeded(GenerationStage.QUERY_EMBEDDING, fingerprint, null));
        GenerationWorkFailure failure = assertFailure(() -> results.loadEmbedding(claim),
                QaModelStageWorker.RESULT_MISSING, false);
        assertThat(failure.getCause()).isInstanceOf(IllegalArgumentException.class);

        storeResult(GenerationStage.QUERY_EMBEDDING,
                succeeded(GenerationStage.QUERY_EMBEDDING, fingerprint, "{invalid"));
        failure = assertFailure(() -> results.loadEmbedding(claim),
                QaModelStageWorker.RESULT_MISSING, false);
        assertThat(failure.getCause()).isInstanceOf(IllegalArgumentException.class);

        String rerankPayload = codec.encodeRerank(new Rerank(fingerprint, "embedding-fp",
                List.of(), List.of(new Score("ev-1", 0.5)), java.util.Map.of(), null, false));
        storeResult(GenerationStage.QUERY_EMBEDDING,
                succeeded(GenerationStage.QUERY_EMBEDDING, fingerprint, rerankPayload));
        failure = assertFailure(() -> results.loadEmbedding(claim),
                QaModelStageWorker.RESULT_MISSING, false);
        assertThat(failure.getCause()).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void loadEmbeddingRejectsFingerprintMismatch() {
        String payload = codec.encodeEmbedding(
                new QueryEmbedding("replaced-fingerprint", new float[] {0.5f}, List.of(), null, null));
        storeResult(GenerationStage.QUERY_EMBEDDING,
                succeeded(GenerationStage.QUERY_EMBEDDING, "stored-fingerprint", payload));

        assertFailure(() -> results.loadEmbedding(claim),
                QaModelStageWorker.FINGERPRINT_MISMATCH, false);
    }

    @Test
    void loadEmbeddingRejectsNonFiniteVector() {
        String fingerprint = "embedding-fp";
        String payload = "{\"fingerprint\":\"" + fingerprint + "\",\"vector\":[1e39],\"queries\":[]}";
        storeResult(GenerationStage.QUERY_EMBEDDING,
                succeeded(GenerationStage.QUERY_EMBEDDING, fingerprint, payload));

        Throwable thrown = catchThrowable(() -> results.loadEmbedding(claim));

        assertThat(thrown).isInstanceOf(GenerationWorkFailure.class);
        assertThat(((GenerationWorkFailure) thrown).failureCode()).isEqualTo(
                RagException.QUERY_VECTOR_INVALID);
    }

    @Test
    void loadRerankReturnsPersistedScoresAndQueriesSucceededRerankResult() {
        String fingerprint = "rerank-fp";
        List<CandidateRef> candidates = List.of(
                new CandidateRef("ev-1", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                        "chunk-1", "scope-1", "gen-1", 2L, 3L, 1),
                new CandidateRef("ev-2", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                        "chunk-2", "scope-1", "gen-1", 2L, 4L, 2));
        List<Score> scores = List.of(new Score("ev-1", 0.75), new Score("ev-2", 0.25));
        String payload = codec.encodeRerank(new Rerank(fingerprint, "embedding-fp", candidates,
                scores, java.util.Map.of(), null, false));
        storeResult(GenerationStage.RERANK,
                succeeded(GenerationStage.RERANK, fingerprint, payload));

        QaStageResults.PersistedRerank loaded = results.loadRerank(claim);

        assertThat(loaded.fingerprint()).isEqualTo(fingerprint);
        assertThat(loaded.embeddingFingerprint()).isEqualTo("embedding-fp");
        assertThat(loaded.candidates()).containsExactlyElementsOf(candidates);
        assertThat(loaded.scores()).containsExactlyElementsOf(scores);
        verify(stageStore).findFirstByGenerationIdAndStageAndTaskStateOrderByStageRevisionDesc(
                generationId, GenerationStage.RERANK, TaskState.SUCCEEDED);
    }

    @Test
    void loadRerankReportsMissingSucceededResult() {
        storeResult(GenerationStage.RERANK, null);

        assertFailure(() -> results.loadRerank(claim), QaModelStageWorker.RESULT_MISSING, false);
    }

    @Test
    void loadRerankMapsNullMalformedAndWrongStagePayloadsToMissingResult() {
        String fingerprint = "rerank-fp";
        storeResult(GenerationStage.RERANK,
                succeeded(GenerationStage.RERANK, fingerprint, null));
        GenerationWorkFailure failure = assertFailure(() -> results.loadRerank(claim),
                QaModelStageWorker.RESULT_MISSING, false);
        assertThat(failure.getCause()).isInstanceOf(IllegalArgumentException.class);

        storeResult(GenerationStage.RERANK,
                succeeded(GenerationStage.RERANK, fingerprint, "{invalid"));
        failure = assertFailure(() -> results.loadRerank(claim),
                QaModelStageWorker.RESULT_MISSING, false);
        assertThat(failure.getCause()).isInstanceOf(IllegalArgumentException.class);

        String embeddingPayload = codec.encodeEmbedding(
                new QueryEmbedding(fingerprint, new float[] {0.5f}, List.of(), null, null));
        storeResult(GenerationStage.RERANK,
                succeeded(GenerationStage.RERANK, fingerprint, embeddingPayload));
        failure = assertFailure(() -> results.loadRerank(claim),
                QaModelStageWorker.RESULT_MISSING, false);
        assertThat(failure.getCause()).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void loadRerankRejectsFingerprintMismatch() {
        String payload = codec.encodeRerank(new Rerank("replaced-fingerprint", "embedding-fp",
                List.of(), List.of(new Score("ev-1", 0.5)), java.util.Map.of(), null, false));
        storeResult(GenerationStage.RERANK,
                succeeded(GenerationStage.RERANK, "stored-fingerprint", payload));

        assertFailure(() -> results.loadRerank(claim), QaModelStageWorker.FINGERPRINT_MISMATCH,
                false);
    }

    @Test
    void loadsPlanResultAndRejectsFingerprintOrPayloadMismatch() {
        RetrievalPlan plan = new RetrievalPlan("plan-fp", List.of(
                new RetrievalPlan.QueryPlan("问题", List.of("事实")),
                new RetrievalPlan.QueryPlan("子问题")), false, null);
        String payload = codec.encodePlan(plan);
        storeResult(GenerationStage.PLAN,
                succeeded(GenerationStage.PLAN, "plan-fp", payload));

        QaStageResults.PersistedPlan loaded = results.loadPlan(claim, "plan-fp");

        assertThat(loaded.fingerprint()).isEqualTo("plan-fp");
        assertThat(loaded.plan().queries()).extracting(RetrievalPlan.QueryPlan::query)
                .containsExactly("问题", "子问题");
        assertThat(results.findSucceededPlan(claim, "plan-fp")).isPresent();
        assertFailure(() -> results.loadPlan(claim, "other-fp"),
                QaModelStageWorker.FINGERPRINT_MISMATCH, false);

        storeResult(GenerationStage.PLAN,
                succeeded(GenerationStage.PLAN, "stored-fp", payload));
        assertFailure(() -> results.loadPlan(claim, "plan-fp"),
                QaModelStageWorker.FINGERPRINT_MISMATCH, false);

        storeResult(GenerationStage.PLAN,
                succeeded(GenerationStage.PLAN, "plan-fp", "{invalid"));
        assertFailure(() -> results.loadPlan(claim, "plan-fp"), QaModelStageWorker.RESULT_MISSING, false);
        storeResult(GenerationStage.PLAN, null);
        assertFailure(() -> results.loadPlan(claim, "plan-fp"), QaModelStageWorker.RESULT_MISSING, false);
    }

    @Test
    void loadEmbeddingReturnsPlanBoundQueriesAndTargetMetadata() {
        String fingerprint = "embedding-v2-fp";
        RetrievalTarget target = new RetrievalTarget("embed-model", 3, "gen-1");
        String payload = codec.encodeEmbedding(new QueryEmbedding(fingerprint,
                new float[] {0.25f, -0.5f, 0f}, List.of(
                        new RagPipeline.QueryVector("问题", new float[] {0.25f, -0.5f, 0f}),
                        new RagPipeline.QueryVector("子问题", new float[] {0f, 1f, 0f})),
                "plan-fp", target));
        storeResult(GenerationStage.QUERY_EMBEDDING,
                succeeded(GenerationStage.QUERY_EMBEDDING, fingerprint, payload));

        QaStageResults.PersistedEmbedding loaded = results.loadEmbedding(claim);

        assertThat(loaded.planFingerprint()).isEqualTo("plan-fp");
        assertThat(loaded.target()).isEqualTo(target);
        assertThat(loaded.queries()).extracting(RagPipeline.QueryVector::query)
                .containsExactly("问题", "子问题");
        assertThat(loaded.vector()).containsExactly(0.25f, -0.5f, 0f);
    }

    private void storeResult(GenerationStage stage, QaGenerationModelStageEntity row) {
        when(stageStore.findFirstByGenerationIdAndStageAndTaskStateOrderByStageRevisionDesc(
                generationId, stage, TaskState.SUCCEEDED)).thenReturn(Optional.ofNullable(row));
    }

    private QaGenerationModelStageEntity succeeded(GenerationStage stage, String fingerprint,
            String payload) {
        QaGenerationModelStageEntity row = QaGenerationModelStageEntity.queued(UUID.randomUUID(),
                UUID.randomUUID(), generationId, 1L, stage, "test-route", 1, NOW);
        assertThat(row.beginRun(1, NOW)).isTrue();
        assertThat(row.succeed(fingerprint, fingerprint, payload, NOW)).isTrue();
        return row;
    }

    private static QaStageClaim claim(UUID generationId) {
        return new QaStageClaim(UUID.randomUUID(), UUID.randomUUID(), generationId,
                UUID.randomUUID(), UUID.randomUUID(), AccessLevel.STUDENT, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), List.of(), GenerationStage.QUERY_EMBEDDING,
                1L, 1, 1, UUID.randomUUID(), 1L, 0L, NOW, NOW.plusSeconds(120),
                NOW.plusSeconds(60), DEFAULT_OPTIONS);
    }

    private static GenerationWorkFailure assertFailure(ThrowingCallable action, String code,
            boolean retryable) {
        Throwable thrown = catchThrowable(action);
        assertThat(thrown).isInstanceOf(GenerationWorkFailure.class);
        GenerationWorkFailure failure = (GenerationWorkFailure) thrown;
        assertThat(failure.failureCode()).isEqualTo(code);
        assertThat(failure.retryable()).isEqualTo(retryable);
        return failure;
    }
}
