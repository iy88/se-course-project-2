package io.github.iy88.project2.qa.stream;

import java.util.Objects;
import java.util.UUID;

/** Stable credentials fixed by the generator before the first persistence attempt of a batch. */
public record StreamBatchCredentials(UUID generationId, UUID sessionId, UUID answerVersionId,
        UUID attemptId, long producerExecutionEpoch, long batchNo, String payloadHash) {
    public StreamBatchCredentials {
        requireId(generationId, "generationId");
        requireId(sessionId, "sessionId");
        requireId(answerVersionId, "answerVersionId");
        requireId(attemptId, "attemptId");
        if (producerExecutionEpoch < 1) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "producerExecutionEpoch must be positive");
        }
        if (batchNo < 1) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST, "batchNo must be positive");
        }
        if (payloadHash == null || payloadHash.isBlank()) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST, "payloadHash is required");
        }
    }

    private static void requireId(UUID value, String name) {
        Objects.requireNonNull(value, name + " is required");
    }
}
