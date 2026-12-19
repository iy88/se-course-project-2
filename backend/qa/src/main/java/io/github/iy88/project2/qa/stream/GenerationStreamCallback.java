package io.github.iy88.project2.qa.stream;

import java.time.Instant;
import java.util.UUID;

/** Generation-owned locking and watermark updates invoked inside the stream transaction. */
public interface GenerationStreamCallback {
    GenerationStreamLock lockStreamStateInTx(UUID sessionId, UUID generationId, UUID answerVersionId);

    /** Applies public part accumulation for a delta while the generation row is locked. */
    default void appendDeltaInTx(UUID answerVersionId, StreamEvents.Delta delta) {
    }

    void updateCommittedBatchInTx(UUID generationId, UUID attemptId, long producerExecutionEpoch,
            long batchNo);

    /** Verifies the immutable model completion receipt; returns false when it is missing or mismatched. */
    boolean verifyFinalCredentialInTx(StreamTerminalCredential credential);

    void markTerminalInTx(UUID generationId, UUID answerVersionId, String terminalState,
            String failureCode, Instant endedAt);

    record GenerationStreamLock(UUID generationId, UUID sessionId, UUID answerVersionId, String state,
            UUID streamAttemptId, long streamProducerExecutionEpoch, long committedBatchNo,
            Instant generationDeadline) {
        public boolean terminal() {
            return "COMPLETED".equals(state) || "FAILED".equals(state);
        }
    }
}
