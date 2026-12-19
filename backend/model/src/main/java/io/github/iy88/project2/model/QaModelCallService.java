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
            return notAuthorized(call.callId(), CallState.NOT_SENT, ModelUsagePort.Outcome.PREPARED,
                    "MODEL_DEADLINE_EXPIRED", false, null, null);
        }
        ModelProviderLimiter.Decision admission;
        try {
            admission = limiter.acquire(new ModelProviderLimiter.PermitRequest(quotaGroup, call.provider(),
                    call.model(), call.operation(), call.purpose(), call.estimatedTokens(), call.deadline()));
        } catch (RuntimeException unavailable) {
            return notAuthorized(call.callId(), CallState.PROVIDER_LIMITED, ModelUsagePort.Outcome.PREPARED,
                    LIMITER_UNAVAILABLE, true, null, null);
        }
        if (admission instanceof ModelProviderLimiter.Denied denied) {
            String code = denied.reason() == ModelProviderLimiter.DenialReason.UNAVAILABLE
                    ? LIMITER_UNAVAILABLE : RATE_LIMITED;
            return notAuthorized(call.callId(), CallState.PROVIDER_LIMITED, ModelUsagePort.Outcome.PREPARED,
                    code, denied.reason() != ModelProviderLimiter.DenialReason.UNAVAILABLE, denied.retryAt(), null);
        }
        var permit = (ModelProviderLimiter.Permit) admission;
        Instant sendBefore = earliest(permit.sendBefore(), call.deadline());
        if (!startedAt.isBefore(sendBefore) || !permit.expiresAt().isAfter(startedAt)) {
            limiter.release(permit.permitRef());
            return notAuthorized(call.callId(), CallState.NOT_SENT, ModelUsagePort.Outcome.PREPARED,
                    "MODEL_SEND_WINDOW_EXPIRED", false, null, null);
        }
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
            return rejected(call.callId(), rejected);
        } catch (RuntimeException failure) {
            limiter.release(permit.permitRef());
            return notAuthorized(call.callId(), CallState.NOT_SENT, ModelUsagePort.Outcome.PREPARED,
                    "MODEL_AUTHORIZATION_UNCONFIRMED", true, null, null);
        }
        Instant effectiveSendBefore = earliest(earliest(sendBefore, call.deadline()),
                earliest(authorization.sendBefore(), permit.expiresAt()));
        if (!clock.instant().isBefore(effectiveSendBefore)) {
            limiter.release(permit.permitRef());
            cancelBeforeDispatch(call.callId(), startedAt, authorization, "MODEL_SEND_WINDOW_EXPIRED");
            return notAuthorized(call.callId(), CallState.NOT_SENT, ModelUsagePort.Outcome.PREPARED,
                    "MODEL_SEND_WINDOW_EXPIRED", false, null, null);
        }
        boolean confirmed;
        try {
            confirmed = attempts.confirmDispatch(call.callId(), clock.instant());
        } catch (RuntimeException unconfirmed) {
            limiter.release(permit.permitRef());
            return notAuthorized(call.callId(), CallState.UNKNOWN, ModelUsagePort.Outcome.PREPARED,
                    "MODEL_DISPATCH_UNCONFIRMED", false, null, null);
        }
        if (!confirmed) {
            limiter.release(permit.permitRef());
            return notAuthorized(call.callId(), CallState.NOT_SENT, ModelUsagePort.Outcome.PREPARED,
                    "MODEL_DISPATCH_NOT_CONFIRMED", false, null, null);
        }
        Instant sentAt = clock.instant();
        ProviderReply reply;
        try {
            reply = callback.invoke(new ProviderInvocation(call.callId(), call.taskId(), call.itemId(),
                    call.answerVersionId(), call.provider(), call.model(), call.operation(), call.purpose(),
                    sentAt, effectiveSendBefore));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            reply = ProviderReply.unknown("MODEL_PROVIDER_INTERRUPTED");
        } catch (Exception failure) {
            reply = ProviderReply.unknown("MODEL_PROVIDER_RESULT_UNKNOWN");
        } finally {
            limiter.release(permit.permitRef());
        }
        if (reply == null) {
            reply = ProviderReply.unknown("MODEL_PROVIDER_RESULT_UNKNOWN");
        }
        return finish(call.callId(), startedAt, authorization, reply, call.purpose());
    }

    private CallResult finish(UUID callId, Instant startedAt, ModelBudgetPort.Authorization authorization,
            ProviderReply reply, ModelUsagePort.Purpose purpose) {
        ModelUsagePort.Outcome outcome;
        if (reply.unknownOutcome()) {
            outcome = ModelUsagePort.Outcome.UNKNOWN;
        } else if (reply.success()) {
            outcome = ModelUsagePort.Outcome.SUCCEEDED;
        } else {
            outcome = ModelUsagePort.Outcome.FAILED;
        }
        String errorCode = reply.success() && !reply.unknownOutcome() ? null
                : firstNonBlank(reply.errorCode(), "MODEL_PROVIDER_FAILURE");
        ModelBudgetPort.Usage usage = reply.usage();
        if (usage == null) {
            usage = ModelBudgetPort.Usage.EMPTY;
        }
        if (purpose == ModelUsagePort.Purpose.SEARCH_QUERY || purpose == ModelUsagePort.Purpose.COURSE_INDEX
                || purpose == ModelUsagePort.Purpose.MATERIAL_INDEX || purpose == ModelUsagePort.Purpose.QA_QUERY
                || purpose == ModelUsagePort.Purpose.QA_RERANK) {
            // Rerank and embedding are input-rated; ignore a provider output count if one is present.
            usage = new ModelBudgetPort.Usage(usage.tokensIn(), null, usage.totalTokens(),
                    usage.imageInputTokens(), usage.rerankQueryUnits(), usage.rerankDocumentUnits(),
                    usage.cacheHitTokens());
        }
        BigDecimal cost = authorization.tokenCreditRates().cost(usage);
        Instant endedAt = clock.instant();
        long latency = Math.max(0, Duration.between(startedAt, endedAt).toMillis());
        boolean constrained = !authorization.exempt();
        ModelBudgetPort.SettlementState state = settlementState(usage);
        CallResult result;
        if (cost != null) {
            ModelBudgetPort.Settlement settlement = constrained
                    ? new ModelBudgetPort.Settlement(callId, cost, usage, state, reply.providerRequestId(), outcome)
                    : null;
            boolean updated = attempts.finishSettled(callId, outcome, endedAt, latency, usage.tokensIn(), usage.tokensOut(),
                    usage.totalTokens(), usage.cacheHitTokens(), reply.providerRequestId(), errorCode, cost,
                    budget, settlement, reply.receipt());
            requireCurrent(updated);
            result = result(callId, outcome, true, true, cost, usage, reply.providerRequestId(), errorCode,
                    reply.retryable(), null);
        } else {
            ModelBudgetPort.ReleaseBasis basis = constrained
                    ? new ModelBudgetPort.ReleaseBasis(ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE,
                            "NO_CREDIBLE_USAGE", reply.success() && !reply.unknownOutcome()
                                    ? "MISSING_USAGE_UNKNOWN" : "PROVIDER_FAILURE_UNKNOWN_USAGE")
                    : null;
            boolean updated = attempts.finishReleased(callId, outcome, endedAt, latency, usage.tokensIn(), usage.tokensOut(),
                    usage.totalTokens(), usage.cacheHitTokens(), reply.providerRequestId(), errorCode, null,
                    budget, basis, reply.receipt());
            requireCurrent(updated);
            result = result(callId, outcome, true, true, null, usage, reply.providerRequestId(), errorCode,
                    reply.retryable(), null);
        }
        return result;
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
