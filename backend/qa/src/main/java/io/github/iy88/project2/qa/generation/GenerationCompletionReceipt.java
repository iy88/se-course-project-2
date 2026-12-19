package io.github.iy88.project2.qa.generation;

import java.util.Objects;
import java.util.UUID;

/** Immutable model completion credential bound to one QA stream attempt and sealed batch. */
public record GenerationCompletionReceipt(UUID generationId, UUID taskId, UUID attemptId,
        long producerExecutionEpoch, long finalBatchNo) {
    public interface Reader {
        java.util.Optional<GenerationCompletionReceipt> findCompletionReceiptByTaskId(UUID id);

        java.util.Optional<GenerationCompletionReceipt> findLatestCompletionReceipt(UUID id);
    }

    public GenerationCompletionReceipt {
        Objects.requireNonNull(generationId, "generationId is required");
        Objects.requireNonNull(taskId, "taskId is required");
        Objects.requireNonNull(attemptId, "attemptId is required");
        if (producerExecutionEpoch < 1) {
            throw new IllegalArgumentException("producerExecutionEpoch must be positive");
        }
        if (finalBatchNo < 0) {
            throw new IllegalArgumentException("finalBatchNo must not be negative");
        }
    }
}
