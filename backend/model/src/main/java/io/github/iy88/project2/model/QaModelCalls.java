package io.github.iy88.project2.model;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One provider call boundary used by QA orchestration. The caller supplies the provider callback;
 * this service owns provider permits, one-time outbound authorization, rate snapshots, settlement
 * and recovery, and invokes the callback at most once after a committed send decision.
 */
public interface QaModelCalls {

    enum CallState {
        SUCCEEDED,
        FAILED,
        UNKNOWN,
        NOT_SENT,
        BUDGET_DENIED,
        PROVIDER_LIMITED,
        STALE_EXECUTION,
        ALREADY_PREPARED
    }

    record QaCall(UUID taskId, UUID itemId, UUID callId, UUID retryOfCallId, long executionEpoch,
            UUID answerVersionId, UUID requestId, String caller, String businessRef, String stage,
            String provider, String model, ModelUsagePort.Operation operation, ModelUsagePort.Purpose purpose,
            ModelBudgetPort.Actor actor, String pricingVersion, ModelCosting.Rates rates, long estimatedTokens,
            Instant deadline, String requestKey, Integer inputCount, Integer dimensions) {

        public QaCall {
            if (callId == null || provider == null || provider.isBlank() || model == null || model.isBlank()
                    || operation == null || purpose == null || actor == null || rates == null || deadline == null) {
                throw new IllegalArgumentException("QA model call fields are invalid");
            }
            if (estimatedTokens < -1) {
                throw new IllegalArgumentException("Estimated tokens must not be negative");
            }
            if (taskId != null && executionEpoch < 0) {
                throw new IllegalArgumentException("Execution epoch must not be negative");
            }
        }

        public QaCall(UUID callId, String provider, String model, ModelUsagePort.Operation operation,
                ModelUsagePort.Purpose purpose, ModelBudgetPort.Actor actor, String pricingVersion,
                ModelCosting.Rates rates, long estimatedTokens, Instant deadline) {
            this(null, null, callId, null, 0L, null, null, null, null, null, provider, model, operation,
                    purpose, actor, pricingVersion, rates, estimatedTokens, deadline, null, null, null);
        }
    }

    record ProviderInvocation(UUID callId, UUID taskId, UUID itemId, UUID answerVersionId, String provider,
            String model, ModelUsagePort.Operation operation, ModelUsagePort.Purpose purpose, Instant sentAt,
            Instant sendBefore, Runnable sendGuard) {
        public void verifySendWindow() {
            sendGuard.run();
        }
    }

    @FunctionalInterface
    interface ProviderCallback {
        ProviderReply invoke(ProviderInvocation invocation) throws Exception;
    }

    record ProviderReply(boolean success, ModelBudgetPort.Usage usage, String providerRequestId,
            String errorCode, boolean unknownOutcome, boolean retryable, ModelCompletionReceipt receipt) {
        public ProviderReply(boolean success, ModelBudgetPort.Usage usage, String providerRequestId,
                String errorCode, boolean unknownOutcome, boolean retryable) {
            this(success, usage, providerRequestId, errorCode, unknownOutcome, retryable, null);
        }

        public ProviderReply {
            usage = usage == null ? ModelBudgetPort.Usage.EMPTY : usage;
            if (!success && (errorCode == null || errorCode.isBlank())) {
                throw new IllegalArgumentException("A failed provider reply requires an error code");
            }
        }

        public static ProviderReply success(String providerRequestId, ModelBudgetPort.Usage usage) {
            return new ProviderReply(true, usage, providerRequestId, null, false, false);
        }

        public static ProviderReply failure(String errorCode, boolean retryable) {
            return new ProviderReply(false, ModelBudgetPort.Usage.EMPTY, null, errorCode, false, retryable);
        }

        public static ProviderReply unknown(String errorCode) {
            return new ProviderReply(false, ModelBudgetPort.Usage.EMPTY, null, errorCode, true, false);
        }
    }

    record CallResult(UUID callId, CallState state, ModelUsagePort.Outcome outcome, boolean sent,
            boolean providerInvoked, BigDecimal costPoints, ModelBudgetPort.Usage usage, String providerRequestId,
            String errorCode, boolean retryable, Instant retryAt, ModelBudgetPort.DenialReason denialReason) {

        public CallResult {
            usage = usage == null ? ModelBudgetPort.Usage.EMPTY : usage;
        }

        public boolean succeeded() {
            return state == CallState.SUCCEEDED;
        }
    }

    CallResult call(QaCall call, ProviderCallback callback);

    /** Ends attempts whose authorized send window expired without a confirmed dispatch. */
    int recoverExpired();
}
