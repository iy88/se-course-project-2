package io.github.iy88.project2.model;

import java.util.Objects;
import java.util.UUID;

/** Immutable completion credential recorded with a successful QA generation model result. */
public record ModelCompletionReceipt(UUID generationId, UUID taskId, UUID attemptId,
        long producerExecutionEpoch, long finalBatchNo) {
    public ModelCompletionReceipt {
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
