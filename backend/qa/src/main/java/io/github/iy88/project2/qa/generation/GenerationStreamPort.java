package io.github.iy88.project2.qa.generation;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Terminal seam to the QA stream slice. In the caller transaction the stream layer appends the
 * terminal event and owns batch/finalization state; generation never writes stream tables.
 */
public interface GenerationStreamPort {
    void appendTerminalInTx(UUID sessionId, UUID answerVersionId, String terminalState,
            String failureCode, Instant endedAt);

    /**
     * Returns a committed terminal receipt when the stream slice already finalized this answer.
     * The timeout scanner must prefer this receipt instead of inventing or reviving a terminal.
     */
    default Optional<CommittedTerminal> committedTerminalInTx(UUID generationId, UUID answerVersionId) {
        return Optional.empty();
    }

    /**
     * Returns true only when an immutable model completion receipt exists for the current attempt,
     * execution epoch and committed watermark, allowing timeout recovery to finish successfully.
     */
    default boolean canCompleteFromReceiptInTx(UUID generationId, UUID answerVersionId) {
        return false;
    }

    /** Raised before any terminal write when no valid immutable completion credential exists. */
    class MissingCompletionCredentialException extends RuntimeException {
        public MissingCompletionCredentialException(String message) {
            super(message);
        }
    }

    record CommittedTerminal(String terminalState, String failureCode, Instant endedAt) {
        public CommittedTerminal {
            if (!"COMPLETED".equals(terminalState) && !"FAILED".equals(terminalState)) {
                throw new IllegalArgumentException("committed terminal state is invalid");
            }
            if (endedAt == null) {
                throw new IllegalArgumentException("committed terminal endedAt is required");
            }
        }
    }
}
