package io.github.iy88.project2.model;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Persistence boundary for model attempts and atomic budget authorization/settlement. */
public interface ModelAttemptStore {

    record PreparedCall(UUID callId, UUID taskId, UUID itemId, UUID answerVersionId, long executionEpoch,
            String provider, String model, ModelUsagePort.Operation operation, ModelUsagePort.Purpose purpose,
            Instant startedAt, Integer inputCount, Integer dimensions, UUID retryOfCallId, String requestKey,
            String providerPermitRef, Instant providerPermitExpiresAt, ModelCosting.Rates rates) { }

    ModelBudgetPort.Authorization prepareAuthorized(PreparedCall call, ModelBudgetPort.AuthorizationRequest request,
            ModelBudgetPort budget);

    /** Atomically confirms the single dispatch; false means the attempt is stale, expired or already sent. */
    boolean confirmDispatch(UUID callId, Instant now);

    boolean finishSettled(UUID callId, ModelUsagePort.Outcome outcome, Instant endedAt, Long latencyMs,
            Long tokensIn, Long tokensOut, Long totalTokens, Long cacheHitInputTokens,
            String providerRequestId, String errorCode, BigDecimal actualCost, ModelBudgetPort budget,
            ModelBudgetPort.Settlement settlement);

    boolean finishReleased(UUID callId, ModelUsagePort.Outcome outcome, Instant endedAt, Long latencyMs,
            Long tokensIn, Long tokensOut, Long totalTokens, Long cacheHitInputTokens,
            String providerRequestId, String errorCode, BigDecimal actualCost, ModelBudgetPort budget,
            ModelBudgetPort.ReleaseBasis basis);

    /** Finishes the attempt and records the immutable QA completion credential in one transaction. */
    default boolean finishSettled(UUID callId, ModelUsagePort.Outcome outcome, Instant endedAt, Long latencyMs,
            Long tokensIn, Long tokensOut, Long totalTokens, Long cacheHitInputTokens,
            String providerRequestId, String errorCode, BigDecimal actualCost, ModelBudgetPort budget,
            ModelBudgetPort.Settlement settlement, ModelCompletionReceipt completionReceipt) {
        boolean updated = finishSettled(callId, outcome, endedAt, latencyMs, tokensIn, tokensOut, totalTokens,
                cacheHitInputTokens, providerRequestId, errorCode, actualCost, budget, settlement);
        if (updated && completionReceipt != null) {
            if (outcome != ModelUsagePort.Outcome.SUCCEEDED) {
                throw new IllegalArgumentException("completion receipt requires a successful outcome");
            }
            recordCompletionReceipt(completionReceipt);
        }
        return updated;
    }

    /** Finishes the attempt and records the immutable QA completion credential in one transaction. */
    default boolean finishReleased(UUID callId, ModelUsagePort.Outcome outcome, Instant endedAt, Long latencyMs,
            Long tokensIn, Long tokensOut, Long totalTokens, Long cacheHitInputTokens,
            String providerRequestId, String errorCode, BigDecimal actualCost, ModelBudgetPort budget,
            ModelBudgetPort.ReleaseBasis basis, ModelCompletionReceipt completionReceipt) {
        boolean updated = finishReleased(callId, outcome, endedAt, latencyMs, tokensIn, tokensOut, totalTokens,
                cacheHitInputTokens, providerRequestId, errorCode, actualCost, budget, basis);
        if (updated && completionReceipt != null) {
            if (outcome != ModelUsagePort.Outcome.SUCCEEDED) {
                throw new IllegalArgumentException("completion receipt requires a successful outcome");
            }
            recordCompletionReceipt(completionReceipt);
        }
        return updated;
    }

    /** Idempotently inserts an immutable receipt; conflicting values for one task are rejected. */
    default boolean recordCompletionReceipt(ModelCompletionReceipt receipt) {
        throw new UnsupportedOperationException("completion receipts are not supported by this store");
    }

    default Optional<ModelCompletionReceipt> findCompletionReceipt(UUID taskId) {
        return Optional.empty();
    }

    default Optional<ModelCompletionReceipt> findLatestCompletionReceipt(UUID generationId) {
        return Optional.empty();
    }

    void notSent(UUID callId, Instant endedAt, Long latencyMs, String errorCode, ModelBudgetPort budget,
            ModelBudgetPort.ReleaseBasis basis);

    /** Ends abandoned authorized attempts as unknown without resending; returns the number finalized. */
    int recoverExpired(Instant now, Duration grace, ModelBudgetPort budget);
}
