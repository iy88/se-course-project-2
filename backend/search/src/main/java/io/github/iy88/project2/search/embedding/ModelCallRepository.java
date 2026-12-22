package io.github.iy88.project2.search.embedding;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ModelCallRepository {
    void prepare(ModelCall call);

    /**
     * Persists the prepared attempt and its budget authorization in one transaction. Implementations
     * backed by PostgreSQL override this to share the account reservation transaction.
     */
    default ModelBudgetPort.Authorization prepareAuthorized(ModelCall call,
            ModelBudgetPort.AuthorizationRequest request, ModelBudgetPort budget) {
        ModelBudgetPort.Decision decision = budget.authorize(request);
        if (!(decision instanceof ModelBudgetPort.Authorized authorized)) {
            throw new ModelBudgetDeniedException(decision);
        }
        prepare(call);
        authorize(call.callId(), authorized.authorization(), request.sendBefore());
        return authorized.authorization();
    }

    default void recoverExpiredReservations(ModelBudgetPort budget) {
        // Recovery is available only on the persistent repository.
    }

    default void authorize(UUID callId, ModelBudgetPort.Authorization authorization, Instant sendBefore) {
        // Repository doubles without budget columns have nothing extra to persist.
    }

    /** Records the one-time, pre-dispatch send confirmation for an authorized attempt. */
    default void confirmSent(UUID callId, Instant sentAt) {
        // Repository doubles without outbound state still count their finished terminal calls as sent.
    }

    void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
            Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
            String errorCode);

    default void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
            Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
            String errorCode, BigDecimal actualCost) {
        finish(callId, outcome, finishedAt, latencyMs, dimensions, tokensIn, tokensOut, totalTokens,
                providerRequestId, errorCode);
    }

    default void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
            Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, Long cacheHitInputTokens,
            String providerRequestId, String errorCode, BigDecimal actualCost) {
        finish(callId, outcome, finishedAt, latencyMs, dimensions, tokensIn, tokensOut, totalTokens,
                providerRequestId, errorCode, actualCost);
    }

    default void finishSettled(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
            Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
            String errorCode, BigDecimal actualCost, ModelBudgetPort budget,
            ModelBudgetPort.Settlement settlement) {
        finish(callId, outcome, finishedAt, latencyMs, dimensions, tokensIn, tokensOut, totalTokens,
                providerRequestId, errorCode, actualCost);
        if (settlement != null) {
            budget.settle(settlement);
        }
    }

    default void finishReleased(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
            Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
            String errorCode, BigDecimal actualCost, ModelBudgetPort budget,
            ModelBudgetPort.ReleaseBasis basis) {
        finish(callId, outcome, finishedAt, latencyMs, dimensions, tokensIn, tokensOut, totalTokens,
                providerRequestId, errorCode, actualCost);
        if (basis != null) {
            budget.release(callId, basis);
        }
    }

    void notSent(UUID callId, Long latencyMs, String errorCode);

    default void notSent(UUID callId, Instant endedAt, Long latencyMs, String errorCode) {
        notSent(callId, latencyMs, errorCode);
    }

    default void notSentWithRelease(UUID callId, Long latencyMs, String errorCode, ModelBudgetPort budget,
            ModelBudgetPort.ReleaseBasis basis) {
        notSent(callId, latencyMs, errorCode);
        if (basis != null) {
            budget.release(callId, basis);
        }
    }

    default void notSentWithRelease(UUID callId, Instant endedAt, Long latencyMs, String errorCode,
            ModelBudgetPort budget, ModelBudgetPort.ReleaseBasis basis) {
        notSentWithRelease(callId, latencyMs, errorCode, budget, basis);
    }

    List<ModelCall> find(ModelUsagePort.Filter filter, int offset, int limit);

    long count(ModelUsagePort.Filter filter);

    ModelUsagePort.UsageTotals totals(ModelUsagePort.Filter filter);

    List<ModelUsagePort.ModelTotals> byModel(ModelUsagePort.Filter filter);

    List<ModelUsagePort.DailyBucket> daily(ModelUsagePort.Filter filter);

    Instant asOf();

    /** The latest call of an identified request that was sent; an unsent or unconfirmed one is not sent. */
    Optional<ModelCall> lastSentCall(String requestKey);
}
