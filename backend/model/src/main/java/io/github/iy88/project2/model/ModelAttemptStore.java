package io.github.iy88.project2.model;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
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

    /** Registers the claimed QA task and item with the authorization and attempt in one transaction. */
    ModelBudgetPort.Authorization prepareStreamingTaskAuthorized(ModelTask task, PreparedCall call,
            ModelBudgetPort.AuthorizationRequest request, ModelBudgetPort budget);

    /** Atomically confirms the single dispatch; false means the attempt is stale, expired or already sent. */
    boolean confirmDispatch(UUID callId, java.time.Clock clock);

    /** Extend a live, sent attempt only. A lost lease must not be resurrected. */
    boolean renew(UUID callId, Instant now, Instant until);

    /** Returns the effective usage committed with the attempt, or empty if another writer finished it. */
    Optional<ModelBudgetPort.Settlement> finishSettled(ModelBudgetPort.Settlement terminal,
            Instant endedAt, Long latencyMs, String errorCode, ModelBudgetPort budget, boolean exempt,
            ModelCompletionReceipt completionReceipt);

    /** Idempotently inserts an immutable receipt; conflicting values for one task are rejected. */
    boolean recordCompletionReceipt(ModelCompletionReceipt receipt);

    Optional<ModelCompletionReceipt> findCompletionReceipt(UUID taskId);

    Optional<ModelCompletionReceipt> findLatestCompletionReceipt(UUID generationId);

    void notSent(UUID callId, boolean confirmedLocally, Instant endedAt, Long latencyMs, String errorCode,
            ModelBudgetPort budget,
            ModelBudgetPort.ReleaseBasis basis);

    /** Ends abandoned authorized attempts as unknown without resending; returns the number finalized. */
    int recoverExpired(Instant now, Duration grace, ModelBudgetPort budget);
}
