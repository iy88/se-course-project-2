package io.github.iy88.project2.model;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.core.async.runtime.WorkLease;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Owns provider permits, one-time outbound authorization, settlement and recovery for QA calls. */
public final class QaModelCallService implements QaModelCalls {
    private static final String RATE_LIMITED = "MODEL_PROVIDER_RATE_LIMITED";
    private static final String LIMITER_UNAVAILABLE = "MODEL_PROVIDER_LIMITER_UNAVAILABLE";
    private static final String SEND_WINDOW_EXPIRED = "MODEL_SEND_WINDOW_EXPIRED";
    private static final String DISPATCH_NOT_CONFIRMED = "MODEL_DISPATCH_NOT_CONFIRMED";
    private static final String DISPATCH_UNCONFIRMED = "MODEL_DISPATCH_UNCONFIRMED";
    private static final String PRE_SEND_REJECTED = "MODEL_PRE_SEND_REJECTED";

    private final ModelAttemptStore attempts;
    private final ModelBudgetPort budget;
    private final ModelProviderLimiter limiter;
    private final String quotaGroup;
    private final Clock clock;
    private final Duration recoveryGrace;
    private final Duration executionLease;
    private final Duration progressLimit;

    public QaModelCallService(ModelAttemptStore attempts, ModelBudgetPort budget, ModelProviderLimiter limiter,
            String quotaGroup, Clock clock) {
        this(attempts, budget, limiter, quotaGroup, clock, Duration.ofSeconds(60));
    }

    public QaModelCallService(ModelAttemptStore attempts, ModelBudgetPort budget, ModelProviderLimiter limiter,
            String quotaGroup, Clock clock, Duration recoveryGrace) {
        this(attempts, budget, limiter, quotaGroup, clock, recoveryGrace, Duration.ofSeconds(60),
                Duration.ofMinutes(3));
    }

    public QaModelCallService(ModelAttemptStore attempts, ModelBudgetPort budget, ModelProviderLimiter limiter,
            String quotaGroup, Clock clock, Duration recoveryGrace, Duration executionLease, Duration progressLimit) {
        this.executionLease = Objects.requireNonNull(executionLease);
        this.progressLimit = Objects.requireNonNull(progressLimit);
        this.attempts = Objects.requireNonNull(attempts);
        this.budget = Objects.requireNonNull(budget);
        this.limiter = Objects.requireNonNull(limiter);
        if (quotaGroup == null || quotaGroup.isBlank()) {
            throw new IllegalArgumentException("Quota group is required");
        }
        this.quotaGroup = quotaGroup;
        this.clock = Objects.requireNonNull(clock);
        this.recoveryGrace = Objects.requireNonNull(recoveryGrace);
    }

    @Override
    public CallResult call(QaCall call, ProviderCallback callback) {
        return call(call, callback, false);
    }

    @Override
    public CallResult callStreamingTask(QaCall call, ProviderCallback callback) {
        Objects.requireNonNull(call);
        Objects.requireNonNull(callback);
        if (call.purpose() != ModelUsagePort.Purpose.QA_GENERATION
                || call.operation() != ModelUsagePort.Operation.GENERATION
                || call.taskId() == null || call.itemId() == null || call.answerVersionId() == null
                || call.executionEpoch() < 1) {
            throw new IllegalArgumentException("A streaming QA call requires its task, item and execution binding");
        }
        return call(call, invocation -> {
            ProviderReply reply = callback.invoke(invocation);
            if (reply != null && reply.success() && !reply.unknownOutcome()) {
                ModelCompletionReceipt receipt = reply.receipt();
                if (receipt == null || !call.taskId().equals(receipt.taskId())
                        || !call.businessRef().equals(receipt.generationId().toString())) {
                    throw new IllegalStateException("Streaming generation returned a mismatched completion receipt");
                }
            }
            return reply;
        }, true);
    }

    private CallResult call(QaCall call, ProviderCallback callback, boolean streamingTask) {
        Objects.requireNonNull(call);
        Objects.requireNonNull(callback);
        Instant startedAt = clock.instant();
        if (!startedAt.isBefore(call.deadline())) {
            return notSent(call.callId(), "MODEL_DEADLINE_EXPIRED");
        }
        PermitOutcome permitOutcome = acquirePermit(call, startedAt);
        if (permitOutcome.failure() != null) {
            return permitOutcome.failure();
        }
        AuthorizationOutcome authorizationOutcome = authorize(call, startedAt, permitOutcome.permit(),
                permitOutcome.sendBefore(), streamingTask);
        if (authorizationOutcome.failure() != null) {
            return authorizationOutcome.failure();
        }
        return dispatchAndComplete(call, callback, startedAt, authorizationOutcome.authorization(),
                permitOutcome.permit(), authorizationOutcome.effectiveSendBefore());
    }

    private PermitOutcome acquirePermit(QaCall call, Instant startedAt) {
        ModelProviderLimiter.Decision admission;
        try {
            admission = limiter.acquire(new ModelProviderLimiter.PermitRequest(call.callId(), quotaGroup,
                    call.provider(), call.model(), call.operation(), call.purpose(), call.estimatedTokens(),
                    call.deadline()));
        } catch (RuntimeException unavailable) {
            return permitFailure(call.callId(), LIMITER_UNAVAILABLE, null);
        }
        if (admission instanceof ModelProviderLimiter.Denied denied) {
            boolean unavailable = denied.reason() == ModelProviderLimiter.DenialReason.UNAVAILABLE;
            String code = unavailable ? LIMITER_UNAVAILABLE : RATE_LIMITED;
            return permitFailure(call.callId(), code, denied.retryAt());
        }
        var permit = (ModelProviderLimiter.Permit) admission;
        if (!call.callId().toString().equals(permit.permitRef())) {
            limiter.release(permit);
            return new PermitOutcome(null, null,
                    notSent(call.callId(), "MODEL_PROVIDER_PERMIT_INVALID"));
        }
        Instant sendBefore = earliest(permit.sendBefore(), call.deadline());
        if (!startedAt.isBefore(sendBefore) || !permit.expiresAt().isAfter(startedAt)) {
            limiter.release(permit);
            return new PermitOutcome(null, null, notSent(call.callId(), SEND_WINDOW_EXPIRED));
        }
        return new PermitOutcome(permit, sendBefore, null);
    }

    private static PermitOutcome permitFailure(UUID callId, String errorCode, Instant retryAt) {
        return new PermitOutcome(null, null, notAuthorized(callId, CallState.PROVIDER_LIMITED,
                ModelUsagePort.Outcome.PREPARED, errorCode, true, retryAt, null));
    }

    private AuthorizationOutcome authorize(QaCall call, Instant startedAt, ModelProviderLimiter.Permit permit,
            Instant sendBefore, boolean streamingTask) {
        var authorizationRequest = new ModelBudgetPort.AuthorizationRequest(call.callId(), call.actor(),
                call.provider(), call.model(), call.operation(), call.purpose(), call.pricingVersion(),
                call.estimatedTokens(), call.rates().estimate(Math.max(1L, call.estimatedTokens())),
                call.deadline(), permit.permitRef(), permit.expiresAt(), sendBefore);
        var prepared = new ModelAttemptStore.PreparedCall(call.callId(), call.taskId(), call.itemId(),
                call.answerVersionId(), call.executionEpoch(), call.provider(), call.model(), call.operation(),
                call.purpose(), startedAt, call.inputCount(), call.dimensions(), call.retryOfCallId(),
                call.requestKey(), permit.permitRef(), permit.expiresAt(), call.rates());
        ModelBudgetPort.Authorization authorization;
        try {
            authorization = streamingTask
                    ? attempts.prepareStreamingTaskAuthorized(streamingTask(call, startedAt), prepared,
                            authorizationRequest, budget)
                    : attempts.prepareAuthorized(prepared, authorizationRequest, budget);
        } catch (ModelCallRejectedException rejected) {
            limiter.release(permit);
            return new AuthorizationOutcome(null, null, rejected(call.callId(), rejected));
        } catch (RuntimeException failure) {
            limiter.release(permit);
            return new AuthorizationOutcome(null, null, notAuthorized(call.callId(), CallState.NOT_SENT,
                    ModelUsagePort.Outcome.PREPARED, "MODEL_AUTHORIZATION_UNCONFIRMED", true, null, null));
        }
        Instant effectiveSendBefore = earliest(earliest(sendBefore, call.deadline()),
                earliest(authorization.sendBefore(), permit.expiresAt()));
        Instant checkAt = clock.instant();
        if (!checkAt.isBefore(effectiveSendBefore)) {
            return new AuthorizationOutcome(null, null,
                    abortSendWindow(call.callId(), startedAt, authorization, permit));
        }
        if (!verifyPermit(permit, checkAt)) {
            limiter.release(permit);
            if (!clock.instant().isBefore(effectiveSendBefore)) {
                return new AuthorizationOutcome(null, null,
                        cancelForSendWindow(call.callId(), startedAt, authorization));
            }
            cancelBeforeDispatch(call.callId(), startedAt, authorization, LIMITER_UNAVAILABLE);
            return new AuthorizationOutcome(null, null, notAuthorized(call.callId(), CallState.NOT_SENT,
                    ModelUsagePort.Outcome.PREPARED, LIMITER_UNAVAILABLE, true, null, null));
        }
        return new AuthorizationOutcome(authorization, effectiveSendBefore, null);
    }

    private static ModelTask streamingTask(QaCall call, Instant startedAt) {
        ModelTask.Item item = new ModelTask.Item(call.itemId(), call.taskId(), 0,
                call.answerVersionId().toString(), ModelTask.ItemState.RUNNING, 0, null, null);
        return new ModelTask(call.taskId(), call.caller(), call.taskId(), call.businessRef(),
                call.operation(), call.stage(), call.provider(), call.model(), ModelTask.State.RUNNING,
                call.deadline(), 1L, call.executionEpoch(), call.deadline(), null, startedAt, null,
                call.requestKey(), List.of(item));
    }

    private boolean renew(DispatchGuard guard, ModelProviderLimiter.Permit permit) {
        if (!guard.confirmed()) {
            return false;
        }
        Instant now = clock.instant();
        return limiter.renew(permit) && attempts.renew(permit.permitId(), now, now.plus(executionLease));
    }

    private boolean verifyPermit(ModelProviderLimiter.Permit permit, Instant checkAt) {
        try {
            return limiter.verify(permit, checkAt);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private CallResult dispatchAndComplete(QaCall call, ProviderCallback callback, Instant startedAt,
            ModelBudgetPort.Authorization authorization, ModelProviderLimiter.Permit permit,
            Instant effectiveSendBefore) {
        Instant invocationSentAt = clock.instant();
        if (!invocationSentAt.isBefore(effectiveSendBefore)) {
            limiter.release(permit);
            return cancelForSendWindow(call.callId(), startedAt, authorization);
        }
        DispatchGuard guard = new DispatchGuard(call.callId(), permit, effectiveSendBefore);
        ProviderReply reply = null;
        String preDispatchError = null;
        boolean indeterminate = false;
        try (WorkLease lease = WorkLease.start(WorkLease.interval(executionLease), progressLimit,
                () -> renew(guard, permit))) {
            ProviderInvocation invocation = new ProviderInvocation(call.callId(), call.taskId(), call.itemId(),
                    call.answerVersionId(), call.provider(), call.model(), call.operation(), call.purpose(),
                    invocationSentAt, effectiveSendBefore, guard::verify, lease::progress);
            try {
                reply = callback.invoke(invocation);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                if (guard.confirmed()) {
                    reply = ProviderReply.unknown("MODEL_PROVIDER_INTERRUPTED");
                } else {
                    preDispatchError = guard.errorCodeOr("MODEL_PROVIDER_INTERRUPTED");
                    indeterminate = guard.indeterminate();
                }
            } catch (Exception failure) {
                if (guard.confirmed()) {
                    reply = ProviderReply.unknown("MODEL_PROVIDER_RESULT_UNKNOWN");
                } else {
                    preDispatchError = guard.errorCodeOr(PRE_SEND_REJECTED);
                    indeterminate = guard.indeterminate();
                }
            }
            if (preDispatchError == null && !guard.confirmed()) {
                preDispatchError = guard.errorCodeOr(DISPATCH_NOT_CONFIRMED);
                indeterminate = guard.indeterminate();
            }
        } finally {
            limiter.release(permit);
        }
        if (preDispatchError != null) {
            return abortPreDispatch(call.callId(), startedAt, authorization, preDispatchError, indeterminate);
        }
        if (reply == null) {
            reply = ProviderReply.unknown("MODEL_PROVIDER_RESULT_UNKNOWN");
        }
        return finish(call.callId(), startedAt, authorization, call.rates(), reply, call.purpose());
    }

    private CallResult abortPreDispatch(UUID callId, Instant startedAt, ModelBudgetPort.Authorization authorization,
            String errorCode, boolean indeterminate) {
        Instant endedAt = clock.instant();
        long latency = Math.max(0, Duration.between(startedAt, endedAt).toMillis());
        ModelBudgetPort.ReleaseBasis basis = authorization.exempt() ? null
                : new ModelBudgetPort.ReleaseBasis(ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE,
                        "PRE_SEND_CANCELLED", errorCode);
        if (indeterminate) {
            try {
                attempts.notSent(callId, endedAt, latency, errorCode, budget, basis);
            } catch (RuntimeException ignored) {
                // Recovery finalizes the authoritative attempt state after a lost confirmation.
            }
            return notAuthorized(callId, CallState.UNKNOWN, ModelUsagePort.Outcome.PREPARED, errorCode,
                    false, null, null);
        }
        attempts.notSent(callId, endedAt, latency, errorCode, budget, basis);
        return notSent(callId, errorCode);
    }

    private final class DispatchGuard {
        private final UUID callId;
        private final ModelProviderLimiter.Permit permit;
        private final Instant effectiveSendBefore;
        private boolean confirmed;
        private boolean failed;
        private boolean indeterminate;
        private String failureCode;

        private DispatchGuard(UUID callId, ModelProviderLimiter.Permit permit, Instant effectiveSendBefore) {
            this.callId = callId;
            this.permit = permit;
            this.effectiveSendBefore = effectiveSendBefore;
        }

        private synchronized void verify() {
            if (failed) {
                throw new DispatchGuardException(failureCode);
            }
            Instant now = clock.instant();
            if (confirmed) {
                if (!now.isBefore(effectiveSendBefore) || !verifyPermit(permit, now)) {
                    throw new DispatchGuardException(SEND_WINDOW_EXPIRED);
                }
                return;
            }
            if (!now.isBefore(effectiveSendBefore)) {
                fail(SEND_WINDOW_EXPIRED, false);
                throw new DispatchGuardException(failureCode);
            }
            if (!verifyPermit(permit, now)) {
                Instant recheck = clock.instant();
                fail(recheck.isBefore(effectiveSendBefore) ? LIMITER_UNAVAILABLE : SEND_WINDOW_EXPIRED, false);
                throw new DispatchGuardException(failureCode);
            }
            boolean dispatched;
            try {
                dispatched = attempts.confirmDispatch(callId, now);
            } catch (RuntimeException unconfirmed) {
                fail(DISPATCH_UNCONFIRMED, true);
                throw new DispatchGuardException(failureCode);
            }
            if (!dispatched) {
                fail(DISPATCH_NOT_CONFIRMED, false);
                throw new DispatchGuardException(failureCode);
            }
            confirmed = true;
        }

        private void fail(String code, boolean uncertain) {
            failureCode = code;
            indeterminate = uncertain;
            failed = true;
        }

        private synchronized boolean confirmed() {
            return confirmed;
        }

        private synchronized boolean indeterminate() {
            return indeterminate;
        }

        private synchronized String errorCodeOr(String fallback) {
            return failed && failureCode != null ? failureCode : fallback;
        }
    }

    private static final class DispatchGuardException extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        private DispatchGuardException(String code) {
            super(code);
        }
    }

    private record PermitOutcome(ModelProviderLimiter.Permit permit, Instant sendBefore,
            CallResult failure) { }

    private record AuthorizationOutcome(ModelBudgetPort.Authorization authorization,
            Instant effectiveSendBefore, CallResult failure) { }

    private CallResult finish(UUID callId, Instant startedAt, ModelBudgetPort.Authorization authorization,
            ModelCosting.Rates callRates, ProviderReply reply, ModelUsagePort.Purpose purpose) {
        ModelUsagePort.Outcome outcome = outcomeOf(reply);
        String errorCode = errorCodeOf(reply);
        ModelBudgetPort.Usage usage = normalizeUsage(reply.usage(), purpose);
        ModelCosting.Rates rates = authorization.tokenCreditRates() == null
                ? callRates : authorization.tokenCreditRates();
        BigDecimal cost = rates.cost(usage);
        Instant endedAt = clock.instant();
        long latency = Math.max(0, Duration.between(startedAt, endedAt).toMillis());
        if (cost != null) {
            return finishSettled(callId, authorization, reply, outcome, errorCode, usage, cost, endedAt, latency);
        }
        return finishReleased(callId, authorization, reply, outcome, errorCode, usage, endedAt, latency);
    }

    private static ModelUsagePort.Outcome outcomeOf(ProviderReply reply) {
        if (reply.unknownOutcome()) {
            return ModelUsagePort.Outcome.UNKNOWN;
        }
        if (reply.success()) {
            return ModelUsagePort.Outcome.SUCCEEDED;
        }
        return ModelUsagePort.Outcome.FAILED;
    }

    private static String errorCodeOf(ProviderReply reply) {
        if (reply.success() && !reply.unknownOutcome()) {
            return null;
        }
        return firstNonBlank(reply.errorCode(), "MODEL_PROVIDER_FAILURE");
    }

    private static ModelBudgetPort.Usage normalizeUsage(ModelBudgetPort.Usage reported,
            ModelUsagePort.Purpose purpose) {
        ModelBudgetPort.Usage usage = reported == null ? ModelBudgetPort.Usage.EMPTY : reported;
        if (isInputRated(purpose)) {
            // Rerank and embedding are input-rated; ignore a provider output count if one is present.
            return new ModelBudgetPort.Usage(usage.tokensIn(), null, usage.totalTokens(),
                    usage.imageInputTokens(), usage.rerankQueryUnits(), usage.rerankDocumentUnits(),
                    usage.cacheHitTokens());
        }
        return usage;
    }

    private static boolean isInputRated(ModelUsagePort.Purpose purpose) {
        return purpose == ModelUsagePort.Purpose.SEARCH_QUERY || purpose == ModelUsagePort.Purpose.COURSE_INDEX
                || purpose == ModelUsagePort.Purpose.MATERIAL_INDEX || purpose == ModelUsagePort.Purpose.QA_QUERY
                || purpose == ModelUsagePort.Purpose.QA_RERANK;
    }

    private CallResult finishSettled(UUID callId, ModelBudgetPort.Authorization authorization, ProviderReply reply,
            ModelUsagePort.Outcome outcome, String errorCode, ModelBudgetPort.Usage usage, BigDecimal cost,
            Instant endedAt, long latency) {
        ModelBudgetPort.Settlement settlement = authorization.exempt() ? null
                : new ModelBudgetPort.Settlement(callId, cost, usage, settlementState(usage),
                        reply.providerRequestId(), outcome);
        boolean updated = attempts.finishSettled(callId, outcome, endedAt, latency, usage.tokensIn(),
                usage.tokensOut(), usage.totalTokens(), usage.cacheHitTokens(), reply.providerRequestId(),
                errorCode, cost, budget, settlement, reply.receipt());
        requireCurrent(updated);
        return result(callId, outcome, true, true, cost, usage, reply.providerRequestId(), errorCode,
                reply.retryable(), null);
    }

    private CallResult finishReleased(UUID callId, ModelBudgetPort.Authorization authorization, ProviderReply reply,
            ModelUsagePort.Outcome outcome, String errorCode, ModelBudgetPort.Usage usage, Instant endedAt,
            long latency) {
        ModelBudgetPort.ReleaseBasis basis = releaseBasis(authorization, reply);
        boolean updated = attempts.finishReleased(callId, outcome, endedAt, latency, usage.tokensIn(),
                usage.tokensOut(), usage.totalTokens(), usage.cacheHitTokens(), reply.providerRequestId(),
                errorCode, null, budget, basis, reply.receipt());
        requireCurrent(updated);
        return result(callId, outcome, true, true, null, usage, reply.providerRequestId(), errorCode,
                reply.retryable(), null);
    }

    private static ModelBudgetPort.ReleaseBasis releaseBasis(ModelBudgetPort.Authorization authorization,
            ProviderReply reply) {
        if (authorization.exempt()) {
            return null;
        }
        String reason = reply.success() && !reply.unknownOutcome() ? "MISSING_USAGE_UNKNOWN"
                : "PROVIDER_FAILURE_UNKNOWN_USAGE";
        return new ModelBudgetPort.ReleaseBasis(ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE,
                "NO_CREDIBLE_USAGE", reason);
    }

    private static void requireCurrent(boolean updated) {
        if (!updated) {
            throw new IllegalStateException("Model attempt already finalized");
        }
    }

    private static ModelBudgetPort.SettlementState settlementState(ModelBudgetPort.Usage usage) {
        if (!usage.hasReportedUsage()) {
            return ModelBudgetPort.SettlementState.UNKNOWN;
        }
        if (usage.totalTokens() != null || usage.tokensIn() != null && usage.tokensOut() != null) {
            return ModelBudgetPort.SettlementState.ACTUAL;
        }
        return ModelBudgetPort.SettlementState.PARTIAL;
    }

    private void cancelBeforeDispatch(UUID callId, Instant startedAt, ModelBudgetPort.Authorization authorization,
            String errorCode) {
        Instant endedAt = clock.instant();
        long latency = Math.max(0, Duration.between(startedAt, endedAt).toMillis());
        ModelBudgetPort.ReleaseBasis basis = authorization.exempt() ? null
                : new ModelBudgetPort.ReleaseBasis(ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE,
                        "PRE_SEND_CANCELLED", errorCode);
        attempts.notSent(callId, endedAt, latency, errorCode, budget, basis);
    }

    private CallResult abortSendWindow(UUID callId, Instant startedAt,
            ModelBudgetPort.Authorization authorization, ModelProviderLimiter.Permit permit) {
        limiter.release(permit);
        return cancelForSendWindow(callId, startedAt, authorization);
    }

    private CallResult cancelForSendWindow(UUID callId, Instant startedAt,
            ModelBudgetPort.Authorization authorization) {
        cancelBeforeDispatch(callId, startedAt, authorization, SEND_WINDOW_EXPIRED);
        return notSent(callId, SEND_WINDOW_EXPIRED);
    }

    private static CallResult notSent(UUID callId, String errorCode) {
        return notAuthorized(callId, CallState.NOT_SENT, ModelUsagePort.Outcome.PREPARED,
                errorCode, false, null, null);
    }

    private static CallResult rejected(UUID callId, ModelCallRejectedException rejected) {
        return switch (rejected.code()) {
            case BUDGET_DENIED -> {
                ModelBudgetPort.Denied denied = rejected.decision() instanceof ModelBudgetPort.Denied value
                        ? value : null;
                yield new CallResult(callId, CallState.BUDGET_DENIED, ModelUsagePort.Outcome.PREPARED, false,
                        false, null, ModelBudgetPort.Usage.EMPTY, null,
                        denied == null ? "MODEL_BUDGET_DENIED" : budgetDenialCode(denied.reason()),
                        false, denied == null ? null : denied.retryAt(), denied == null ? null : denied.reason());
            }
            case STALE_EXECUTION -> notAuthorized(callId, CallState.STALE_EXECUTION,
                    ModelUsagePort.Outcome.PREPARED, "STALE_EXECUTION", false, null, null);
            case ALREADY_AUTHORIZED, DUPLICATE_CALL -> notAuthorized(callId, CallState.ALREADY_PREPARED,
                    ModelUsagePort.Outcome.PREPARED, "MODEL_CALL_ALREADY_PREPARED", false, null, null);
        };
    }

    private static String budgetDenialCode(ModelBudgetPort.DenialReason reason) {
        return switch (reason) {
            case BUDGET_EXCEEDED -> "MODEL_BUDGET_EXCEEDED";
            case BUDGET_CONCURRENCY_LIMITED -> "MODEL_BUDGET_CONCURRENCY_LIMITED";
        };
    }

    private static CallResult notAuthorized(UUID callId, CallState state, ModelUsagePort.Outcome outcome,
            String errorCode, boolean retryable, Instant retryAt, ModelBudgetPort.DenialReason denialReason) {
        return new CallResult(callId, state, outcome, false, false, null, ModelBudgetPort.Usage.EMPTY, null,
                errorCode, retryable, retryAt, denialReason);
    }

    private static CallResult result(UUID callId, ModelUsagePort.Outcome outcome, boolean sent,
            boolean providerInvoked, BigDecimal cost, ModelBudgetPort.Usage usage, String providerRequestId,
            String errorCode, boolean retryable, Instant retryAt) {
        CallState state = switch (outcome) {
            case SUCCEEDED -> CallState.SUCCEEDED;
            case FAILED -> CallState.FAILED;
            case UNKNOWN -> CallState.UNKNOWN;
            case PREPARED -> CallState.NOT_SENT;
        };
        return new CallResult(callId, state, outcome, sent, providerInvoked, cost, usage, providerRequestId,
                errorCode, retryable, retryAt, null);
    }

    @Override
    public int recoverExpired() {
        return attempts.recoverExpired(clock.instant(), recoveryGrace, budget);
    }

    private static Instant earliest(Instant left, Instant right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return left.isBefore(right) ? left : right;
    }

    private static String firstNonBlank(String first, String fallback) {
        return first == null || first.isBlank() ? fallback : first;
    }
}
