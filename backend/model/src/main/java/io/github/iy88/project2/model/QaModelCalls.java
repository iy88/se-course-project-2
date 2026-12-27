package io.github.iy88.project2.model;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelDispatchTiming;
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

    }

    /** A rejected dispatch is a typed pre-send result, including when raised in a provider callback. */
    final class DispatchGuardException extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;
        private final String code;

        public DispatchGuardException(String code) {
            super(code);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    record ProviderInvocation(UUID callId, UUID taskId, UUID itemId, UUID answerVersionId, String provider,
            String model, ModelUsagePort.Operation operation, ModelUsagePort.Purpose purpose, Instant sentAt,
            Instant sendBefore, Runnable sendGuard, Runnable progressGuard, ModelDispatchTiming timing) {
        public ProviderInvocation(UUID callId, UUID taskId, UUID itemId, UUID answerVersionId, String provider,
                String model, ModelUsagePort.Operation operation, ModelUsagePort.Purpose purpose, Instant sentAt,
                Instant sendBefore, Runnable sendGuard) {
            this(callId, taskId, itemId, answerVersionId, provider, model, operation, purpose, sentAt, sendBefore,
                    sendGuard, () -> { }, new ModelDispatchTiming(purpose, sentAt, sentAt));
        }

        public void progress() {
            progressGuard.run();
        }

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
        public ProviderReply {
            usage = usage == null ? ModelBudgetPort.Usage.EMPTY : usage;
            if (!success && (errorCode == null || errorCode.isBlank())) {
                throw new IllegalArgumentException("A failed provider reply requires an error code");
            }
        }

        public static ProviderReply success(String providerRequestId, ModelBudgetPort.Usage usage) {
            return new ProviderReply(true, usage, providerRequestId, null, false, false, null);
        }

        public static ProviderReply failure(String errorCode, boolean retryable) {
            return new ProviderReply(false, ModelBudgetPort.Usage.EMPTY, null, errorCode, false, retryable,
                    null);
        }

        public static ProviderReply unknown(String errorCode) {
            return new ProviderReply(false, ModelBudgetPort.Usage.EMPTY, null, errorCode, true, false, null);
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

    /** Executes the already-claimed QA streaming stage using its task and item identities. */
    CallResult callStreamingTask(QaCall call, ProviderCallback callback);

    /** Ends attempts whose authorized send window expired without a confirmed dispatch. */
    int recoverExpired();
}
