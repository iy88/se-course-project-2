package io.github.iy88.project2.search.embedding;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.time.Instant;
import java.util.UUID;

public record ModelCall(UUID callId, String provider, String model, ModelUsagePort.Operation operation,
        ModelUsagePort.Purpose purpose, Instant startedAt, ModelUsagePort.Outcome outcome, Long latencyMs,
        Integer inputCount, Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens,
        String providerRequestId, String errorCode, UUID retryOfCallId, String requestKey,
        UUID answerVersionId, Long cacheHitInputTokens, Instant sentAt, Instant endedAt) {

    public boolean sent() {
        return sentAt != null;
    }
}
