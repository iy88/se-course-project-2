package io.github.iy88.project2.model;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Owns provider permits, one-time outbound authorization, settlement and recovery for QA calls. */
public final class QaModelCallService implements QaModelCalls {
    private static final String RATE_LIMITED = "MODEL_PROVIDER_RATE_LIMITED";
    private static final String LIMITER_UNAVAILABLE = "MODEL_PROVIDER_LIMITER_UNAVAILABLE";
    private static final String SEND_WINDOW_EXPIRED = "MODEL_SEND_WINDOW_EXPIRED";

    private final ModelAttemptStore attempts;
    private final ModelBudgetPort budget;
    private final ModelProviderLimiter limiter;
    private final String quotaGroup;
    private final Clock clock;
    private final Duration recoveryGrace;

    public QaModelCallService(ModelAttemptStore attempts, ModelBudgetPort budget, ModelProviderLimiter limiter,
            String quotaGroup, Clock clock) {
        this(attempts, budget, limiter, quotaGroup, clock, Duration.ofSeconds(60));
    }

    public QaModelCallService(ModelAttemptStore attempts, ModelBudgetPort budget, ModelProviderLimiter limiter,
            String quotaGroup, Clock clock, Duration recoveryGrace) {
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
                permitOutcome.sendBefore());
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
            return permitFailure(call.callId(), LIMITER_UNAVAILABLE, true, null);
        }
        if (admission instanceof ModelProviderLimiter.Denied denied) {
            boolean unavailable = denied.reason() == ModelProviderLimiter.DenialReason.UNAVAILABLE;
            String code = unavailable ? LIMITER_UNAVAILABLE : RATE_LIMITED;
            return permitFailure(call.callId(), code, !unavailable, denied.retryAt());
        }
        var permit = (ModelProviderLimiter.Permit) admission;
        if (!call.callId().toString().equals(permit.permitRef())) {
            limiter.release(permit.permitRef());
            return new PermitOutcome(null, null,
                    notSent(call.callId(), "MODEL_PROVIDER_PERMIT_INVALID"));
        }
        Instant sendBefore = earliest(permit.sendBefore(), call.deadline());
        if (!startedAt.isBefore(sendBefore) || !permit.expiresAt().isAfter(startedAt)) {
            limiter.release(permit.permitRef());
            return new PermitOutcome(null, null, notSent(call.callId(), SEND_WINDOW_EXPIRED));
        }
        return new PermitOutcome(permit, sendBefore, null);
    }

    private static PermitOutcome permitFailure(UUID callId, String errorCode, boolean retryable,
            Instant retryAt) {
        return new PermitOutcome(null, null, notAuthorized(callId, CallState.PROVIDER_LIMITED,
                ModelUsagePort.Outcome.PREPARED, errorCode, retryable, retryAt, null));
    }

    private AuthorizationOutcome authorize(QaCall call, Instant startedAt, ModelProviderLimiter.Permit permit,
            Instant sendBefore) {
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
            authorization = attempts.prepareAuthorized(prepared, authorizationRequest, budget);
        } catch (ModelCallRejectedException rejected) {
            limiter.release(permit.permitRef());
            return new AuthorizationOutcome(null, null, rejected(call.callId(), rejected));
        } catch (RuntimeException failure) {
            limiter.release(permit.permitRef());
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
            limiter.release(permit.permitRef());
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
        Instant dispatchAt = clock.instant();
        if (!dispatchAt.isBefore(effectiveSendBefore)) {
            return abortSendWindow(call.callId(), startedAt, authorization, permit);
        }
        CallResult confirmFailure = confirmDispatch(call.callId(), dispatchAt, permit);
        if (confirmFailure != null) {
            return confirmFailure;
        }
        ProviderReply reply = invokeProvider(call, callback, dispatchAt, effectiveSendBefore, permit);
        return finish(call.callId(), startedAt, authorization, reply, call.purpose());
    }

    private CallResult confirmDispatch(UUID callId, Instant dispatchAt, ModelProviderLimiter.Permit permit) {
        boolean confirmed;
        try {
            confirmed = attempts.confirmDispatch(callId, dispatchAt);
        } catch (RuntimeException unconfirmed) {
            limiter.release(permit.permitRef());
            return notAuthorized(callId, CallState.UNKNOWN, ModelUsagePort.Outcome.PREPARED,
                    "MODEL_DISPATCH_UNCONFIRMED", false, null, null);
        }
        if (confirmed) {
            return null;
        }
        limiter.release(permit.permitRef());
        return notAuthorized(callId, CallState.NOT_SENT, ModelUsagePort.Outcome.PREPARED,
                "MODEL_DISPATCH_NOT_CONFIRMED", false, null, null);
    }

    private ProviderReply invokeProvider(QaCall call, ProviderCallback callback, Instant sentAt,
            Instant sendBefore, ModelProviderLimiter.Permit permit) {
        ProviderReply reply;
        try {
            reply = callback.invoke(new ProviderInvocation(call.callId(), call.taskId(), call.itemId(),
                    call.answerVersionId(), call.provider(), call.model(), call.operation(), call.purpose(),
                    sentAt, sendBefore, () -> {
                        Instant now = clock.instant();
                        if (!now.isBefore(sendBefore) || !verifyPermit(permit, now)) {
                            throw new IllegalStateException(SEND_WINDOW_EXPIRED);
                        }
                    }));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            reply = ProviderReply.unknown("MODEL_PROVIDER_INTERRUPTED");
        } catch (Exception failure) {
            reply = ProviderReply.unknown("MODEL_PROVIDER_RESULT_UNKNOWN");
        } finally {
            limiter.release(permit.permitRef());
        }
        return reply == null ? ProviderReply.unknown("MODEL_PROVIDER_RESULT_UNKNOWN") : reply;
    }

    private CallResult abortSendWindow(UUID callId, Instant startedAt,
            ModelBudgetPort.Authorization authorization, ModelProviderLimiter.Permit permit) {
        limiter.release(permit.permitRef());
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

    private record PermitOutcome(ModelProviderLimiter.Permit permit, Instant sendBefore,
            CallResult failure) { }

    private record AuthorizationOutcome(ModelBudgetPort.Authorization authorization,
            Instant effectiveSendBefore, CallResult failure) { }

    private CallResult finish(UUID callId, Instant startedAt, ModelBudgetPort.Authorization authorization,
            ProviderReply reply, ModelUsagePort.Purpose purpose) {
        ModelUsagePort.Outcome outcome = outcomeOf(reply);
        String errorCode = errorCodeOf(reply);
        ModelBudgetPort.Usage usage = normalizeUsage(reply.usage(), purpose);
        BigDecimal cost = authorization.tokenCreditRates().cost(usage);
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

    private static CallResult rejected(UUID callId, ModelCallRejectedException rejected) {
        return switch (rejected.code()) {
            case BUDGET_DENIED -> {
                ModelBudgetPort.Denied denied = rejected.decision() instanceof ModelBudgetPort.Denied value
                        ? value : null;
                yield new CallResult(callId, CallState.BUDGET_DENIED, ModelUsagePort.Outcome.PREPARED, false,
                        false, null, ModelBudgetPort.Usage.EMPTY, null,
                        denied == null ? "MODEL_BUDGET_DENIED" : "MODEL_BUDGET_" + denied.reason().name(),
                        false, denied == null ? null : denied.retryAt(), denied == null ? null : denied.reason());
            }
            case STALE_EXECUTION -> notAuthorized(callId, CallState.STALE_EXECUTION,
                    ModelUsagePort.Outcome.PREPARED, "STALE_EXECUTION", false, null, null);
            case ALREADY_AUTHORIZED, DUPLICATE_CALL -> notAuthorized(callId, CallState.ALREADY_PREPARED,
                    ModelUsagePort.Outcome.PREPARED, "MODEL_CALL_ALREADY_PREPARED", false, null, null);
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
