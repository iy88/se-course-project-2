package io.github.iy88.project2.qa.stream;

import java.util.Objects;
import java.util.UUID;

/** Immutable completion receipt reference verified before sealing a successful stream. */
public record StreamTerminalCredential(UUID generationId, UUID answerVersionId, UUID taskId,
        UUID attemptId, long producerExecutionEpoch, long finalBatchNo) {
    public StreamTerminalCredential {
        Objects.requireNonNull(generationId, "generationId is required");
        Objects.requireNonNull(answerVersionId, "answerVersionId is required");
        Objects.requireNonNull(taskId, "taskId is required");
        Objects.requireNonNull(attemptId, "attemptId is required");
        if (producerExecutionEpoch < 1) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "producerExecutionEpoch must be positive");
        }
        if (finalBatchNo < 0) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "finalBatchNo must not be negative");
        }
    }
}
