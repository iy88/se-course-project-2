package io.github.iy88.project2.qa.async;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort.CandidateRef;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.generation.GenerationStageResultCodec;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity.TaskState;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import java.util.List;
import java.util.Objects;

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
        return new PersistedEmbedding(decoded.fingerprint(), decoded.vector());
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
                decoded.candidates(), decoded.scores());
    }

    record PersistedEmbedding(String fingerprint, float[] vector) { }

    record PersistedRerank(String fingerprint, String embeddingFingerprint,
            List<CandidateRef> candidates, List<GenerationStageResultCodec.Score> scores) {
        PersistedRerank(String fingerprint, String embeddingFingerprint,
                List<GenerationStageResultCodec.Score> scores) {
            this(fingerprint, embeddingFingerprint, List.of(), scores);
        }
    }
}
