package io.github.iy88.project2.qa.async;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort.CandidateRef;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.generation.GenerationStageResultCodec;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity.TaskState;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import io.github.iy88.project2.qa.rag.RetrievalPlan;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.rag.RetrievalTarget;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

final class QaStageResults {
    private final QaGenerationModelStageRepository stageStore;
    private final GenerationStageResultCodec resultCodec = new GenerationStageResultCodec();

    QaStageResults(QaGenerationModelStageRepository stageStore) {
        this.stageStore = Objects.requireNonNull(stageStore);
    }

    PersistedEmbedding loadEmbedding(QaStageClaim claim) {
        QaGenerationModelStageEntity row = stageStore
                .findFirstByGenerationIdAndStageAndTaskStateOrderByStageRevisionDesc(claim.generationId(),
                        GenerationStage.QUERY_EMBEDDING, TaskState.SUCCEEDED)
                .orElseThrow(() -> new GenerationWorkFailure(QaModelStageWorker.RESULT_MISSING, false));
        GenerationStageResultCodec.QueryEmbedding decoded;
        try {
            decoded = resultCodec.decodeEmbedding(row.resultPayload());
        } catch (IllegalArgumentException invalid) {
            throw new GenerationWorkFailure(QaModelStageWorker.RESULT_MISSING, false, invalid);
        }
        if (!Objects.equals(decoded.fingerprint(), row.fingerprint())) {
            throw new GenerationWorkFailure(QaModelStageWorker.FINGERPRINT_MISMATCH, false);
        }
        QaStageSupport.validateVector(decoded.vector());
        return new PersistedEmbedding(decoded.fingerprint(), decoded.vector(), decoded.queries(),
                decoded.planFingerprint(), decoded.target());
    }

    PersistedRerank loadRerank(QaStageClaim claim) {
        QaGenerationModelStageEntity row = stageStore
                .findFirstByGenerationIdAndStageAndTaskStateOrderByStageRevisionDesc(claim.generationId(),
                        GenerationStage.RERANK, TaskState.SUCCEEDED)
                .orElseThrow(() -> new GenerationWorkFailure(QaModelStageWorker.RESULT_MISSING, false));
        GenerationStageResultCodec.Rerank decoded;
        try {
            decoded = resultCodec.decodeRerank(row.resultPayload());
        } catch (IllegalArgumentException invalid) {
            throw new GenerationWorkFailure(QaModelStageWorker.RESULT_MISSING, false, invalid);
        }
        if (!Objects.equals(decoded.fingerprint(), row.fingerprint())) {
            throw new GenerationWorkFailure(QaModelStageWorker.FINGERPRINT_MISMATCH, false);
        }
        return new PersistedRerank(decoded.fingerprint(), decoded.embeddingFingerprint(),
                decoded.candidates(), decoded.scores(), decoded.sources(), decoded.planFingerprint(),
                decoded.contextualQuery());
    }

    Optional<PersistedPlan> findSucceededPlan(QaStageClaim claim, String expectedFingerprint) {
        Objects.requireNonNull(expectedFingerprint, "expectedFingerprint");
        var row = stageStore.findFirstByGenerationIdAndStageAndTaskStateOrderByStageRevisionDesc(
                claim.generationId(), GenerationStage.PLAN, TaskState.SUCCEEDED);
        if (row.isEmpty()) {
            return Optional.empty();
        }
        QaGenerationModelStageEntity stage = row.get();
        RetrievalPlan decoded;
        try {
            decoded = resultCodec.decodePlan(stage.resultPayload());
        } catch (IllegalArgumentException invalid) {
            throw new GenerationWorkFailure(QaModelStageWorker.RESULT_MISSING, false, invalid);
        }
        if (!Objects.equals(decoded.fingerprint(), stage.fingerprint())) {
            throw new GenerationWorkFailure(QaModelStageWorker.FINGERPRINT_MISMATCH, false);
        }
        if (!expectedFingerprint.equals(decoded.fingerprint())) {
            throw new GenerationWorkFailure(QaModelStageWorker.FINGERPRINT_MISMATCH, false);
        }
        return Optional.of(new PersistedPlan(decoded.fingerprint(), decoded));
    }

    PersistedPlan loadPlan(QaStageClaim claim, String expectedFingerprint) {
        return findSucceededPlan(claim, expectedFingerprint)
                .orElseThrow(() -> new GenerationWorkFailure(QaModelStageWorker.RESULT_MISSING, false));
    }

    record PersistedEmbedding(String fingerprint, float[] vector,
            List<RagPipeline.QueryVector> queries, String planFingerprint, RetrievalTarget target) {
        PersistedEmbedding(String fingerprint, float[] vector) {
            this(fingerprint, vector, List.of(), null, null);
        }

        @Override
        public float[] vector() {
            return vector == null ? null : vector.clone();
        }

        PersistedEmbedding {
            queries = queries == null ? List.of() : List.copyOf(queries);
            vector = vector == null ? null : vector.clone();
        }
    }

    record PersistedRerank(String fingerprint, String embeddingFingerprint,
            List<CandidateRef> candidates, List<GenerationStageResultCodec.Score> scores,
            java.util.Map<String, List<io.github.iy88.project2.qa.rag.EvidenceSource>> sources,
            String planFingerprint, boolean contextualQuery) {
        PersistedRerank(String fingerprint, String embeddingFingerprint,
                List<CandidateRef> candidates, List<GenerationStageResultCodec.Score> scores) {
            this(fingerprint, embeddingFingerprint, candidates, scores, java.util.Map.of(), null, false);
        }

        PersistedRerank(String fingerprint, String embeddingFingerprint,
                List<GenerationStageResultCodec.Score> scores) {
            this(fingerprint, embeddingFingerprint, List.of(), scores, java.util.Map.of(), null, false);
        }
    }

    record PersistedPlan(String fingerprint, RetrievalPlan plan) { }
}
