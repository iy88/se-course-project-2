package io.github.iy88.project2.qa.generation;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * D5 working-payload cleanup. Only a terminal generation can release staged vectors, candidates
 * and scores; call metadata, result references, usage, evidence and stream facts stay intact.
 */
public final class QaStagePayloadCleanup {
    private final QaGenerationRepository generations;
    private final QaGenerationModelStageRepository stages;

    public QaStagePayloadCleanup(QaGenerationRepository generations,
            QaGenerationModelStageRepository stages) {
        this.generations = Objects.requireNonNull(generations, "generations");
        this.stages = Objects.requireNonNull(stages, "stages");
    }

    public int clearWorkingPayloadInTx(UUID generationId, Instant clearedAt) {
        if (generationId == null || clearedAt == null) {
            return 0;
        }
        QaGenerationEntity generation = generations.findById(generationId).orElse(null);
        if (generation == null || !generation.terminal()) {
            return 0;
        }
        return stages.clearResultPayloads(generationId, clearedAt);
    }
}
