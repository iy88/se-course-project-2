package io.github.iy88.project2.qa.call;

import io.github.iy88.project2.qa.QaPorts;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Reads the model-side metadata for one actual attempt. V10 qa_llm_call only stores the business
 * relation; provider/model/status timestamps remain on the existing model attempt ledger.
 */
public interface LlmCallMetadataSource {
    record CallMetadata(UUID answerVersionId, UUID taskId, UUID itemId, String purpose,
            String provider, String model, String pricingVersion, QaPorts.CallStatus status,
            Instant startedAt, Instant sentAt, Instant endedAt, String failureCode) {
    }

    Optional<CallMetadata> read(UUID callId);
}
