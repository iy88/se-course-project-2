package io.github.iy88.project2.qa.call;

import io.github.iy88.project2.qa.QaPorts;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * L-owned extension of the frozen trace port. Auxiliary output messages are written by L, while
 * generation output messages are written by R and only bound through recordOutputInTx.
 */
public interface QaLlmTrace extends QaPorts.LlmTracePort {
    /** Writes one immutable PLAN or TITLE assistant output; answer_version_id stays null by schema contract. */
    void recordAuxiliaryOutputMessageInTx(String stage, UUID messageId, String content, String thinking,
            QaPorts.OutputStatus outputStatus, Instant createdAt);

    /** Returns the latest actually sent, non-succeeded call for the same generation and stage. */
    Optional<UUID> findRetryOfCallId(UUID generationId, String stage);

    Optional<QaPorts.LlmMessage> readMessage(UUID messageId);

    Optional<QaPorts.LlmMessage> readOutputMessage(UUID callId);
}
