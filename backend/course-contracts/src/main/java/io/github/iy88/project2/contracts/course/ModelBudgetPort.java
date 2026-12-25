package io.github.iy88.project2.contracts.course;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * Application boundary for personal student/teacher model budgets. The model module computes
 * usage and pricing facts; the account module owns policy, rolling windows, reservations and reset
 * generations. Calls must not hold a database transaction when they enter this port unless the
 * caller explicitly orchestrates the authorization transaction.
 */
public interface ModelBudgetPort {
    enum BudgetMode {
        STUDENT_OR_TEACHER,
        ADMIN_EXEMPT,
        SYSTEM_EXEMPT
    }

    enum WindowType {
        SEVEN_DAY,
        FIVE_HOUR
    }

    enum DenialReason {
        BUDGET_EXCEEDED,
        BUDGET_CONCURRENCY_LIMITED
    }

    enum ActorType {
        ACCOUNT,
        ANONYMOUS,
        SYSTEM
    }

    /** Attribution supplied only by a trusted server-side caller. */
    record Actor(ActorType type, UUID accountId) {
        public Actor {
            if (type == null) {
                throw new IllegalArgumentException("A budget actor type is required");
            }
            if (type == ActorType.ACCOUNT && accountId == null) {
                throw new IllegalArgumentException("An account actor requires an account ID");
            }
            if (type != ActorType.ACCOUNT && accountId != null) {
                throw new IllegalArgumentException("Only an account actor may carry an account ID");
            }
        }

        public static Actor account(UUID accountId) {
            return new Actor(ActorType.ACCOUNT, accountId);
        }

        public static Actor anonymous() {
            return new Actor(ActorType.ANONYMOUS, null);
        }

        public static Actor system() {
            return new Actor(ActorType.SYSTEM, null);
        }
    }

    record Window(WindowType type, UUID windowId, Instant start, Instant end, BigDecimal limit,
            BigDecimal reservedCost, BigDecimal settledCost) { }

    record Authorization(UUID attemptId, BudgetMode budgetMode, boolean exempt, UUID accountId,
            String pricingVersion, UUID reservationId, long policyRevision, long globalResetEpoch,
            long accountResetEpoch, Window sevenDayWindow, Window fiveHourWindow, BigDecimal estimatedCost,
            Instant authorizedAt, Instant sendBefore, ModelCosting.Rates tokenCreditRates) {

        public Authorization(UUID attemptId, BudgetMode budgetMode, boolean exempt, UUID accountId,
                String pricingVersion, UUID reservationId, long policyRevision, long globalResetEpoch,
                long accountResetEpoch, Window sevenDayWindow, Window fiveHourWindow, BigDecimal estimatedCost,
                Instant authorizedAt, Instant sendBefore) {
            this(attemptId, budgetMode, exempt, accountId, pricingVersion, reservationId, policyRevision,
                    globalResetEpoch, accountResetEpoch, sevenDayWindow, fiveHourWindow, estimatedCost, authorizedAt,
                    sendBefore, ModelCosting.INPUT_ONLY);
        }

        public boolean studentOrTeacher() {
            return budgetMode == BudgetMode.STUDENT_OR_TEACHER;
        }
    }

    sealed interface Decision permits Authorized, AlreadyAuthorized, Denied { }

    record Authorized(Authorization authorization) implements Decision {
        public Authorized {
            if (authorization == null) {
                throw new IllegalArgumentException("An authorization is required");
            }
        }
    }

    record AlreadyAuthorized(UUID attemptId) implements Decision {
        public AlreadyAuthorized {
            if (attemptId == null) {
                throw new IllegalArgumentException("An attempt ID is required");
            }
        }
    }

    record Denied(DenialReason reason, Set<WindowType> blockingWindows, Instant retryAt,
            Long retryAfterSeconds) implements Decision {
        public Denied {
            if (reason == null) {
                throw new IllegalArgumentException("A budget denial reason is required");
            }
            blockingWindows = blockingWindows == null ? Set.of() : Set.copyOf(blockingWindows);
        }

        public Denied(DenialReason reason, Set<WindowType> blockingWindows, Instant retryAt) {
            this(reason, blockingWindows, retryAt, null);
        }
    }

    record AuthorizationRequest(UUID attemptId, Actor actor, String provider, String model,
            ModelUsagePort.Operation operation, ModelUsagePort.Purpose purpose, String pricingVersion,
            long estimatedTokens, BigDecimal estimatedCost, Instant deadline, String providerPermitRef,
            Instant providerPermitExpiresAt, Instant sendBefore) {
        public AuthorizationRequest {
            if (attemptId == null || actor == null || provider == null || provider.isBlank()
                    || model == null || model.isBlank() || operation == null || purpose == null) {
                throw new IllegalArgumentException("Model outbound authorization fields are invalid");
            }
            if (estimatedTokens < -1 || estimatedCost != null && estimatedCost.signum() < 0) {
                throw new IllegalArgumentException("Estimated usage must not be negative");
            }
        }
    }

    record Usage(Long tokensIn, Long tokensOut, Long totalTokens, Long imageInputTokens,
            Long rerankQueryUnits, Long rerankDocumentUnits, Long cacheHitTokens, Long reasoningTokens) {
        public Usage(Long tokensIn, Long tokensOut, Long totalTokens, Long imageInputTokens,
                Long rerankQueryUnits, Long rerankDocumentUnits, Long cacheHitTokens) {
            this(tokensIn, tokensOut, totalTokens, imageInputTokens, rerankQueryUnits, rerankDocumentUnits,
                    cacheHitTokens, null);
        }

        public Usage(Long tokensIn, Long tokensOut, Long totalTokens, Long imageInputTokens,
                Long rerankQueryUnits, Long rerankDocumentUnits) {
            this(tokensIn, tokensOut, totalTokens, imageInputTokens, rerankQueryUnits, rerankDocumentUnits, null);
        }

        public static final Usage EMPTY = new Usage(null, null, null, null, null, null);

        public Usage {
            requireNonNegative(reasoningTokens, "reasoningTokens");
            requireNonNegative(cacheHitTokens, "cacheHitTokens");
            if (cacheHitTokens != null && cacheHitTokens > (tokensIn == null ? 0L : tokensIn)) {
                throw new IllegalArgumentException("Cache-hit tokens must be included in input tokens");
            }
            requireNonNegative(tokensIn, "tokensIn");
            requireNonNegative(tokensOut, "tokensOut");
            requireNonNegative(totalTokens, "totalTokens");
            requireNonNegative(imageInputTokens, "imageInputTokens");
            requireNonNegative(rerankQueryUnits, "rerankQueryUnits");
            requireNonNegative(rerankDocumentUnits, "rerankDocumentUnits");
        }

        private static void requireNonNegative(Long value, String name) {
            if (value != null && value < 0) {
                throw new IllegalArgumentException(name + " must not be negative");
            }
        }

        public boolean hasReportedUsage() {
            return tokensIn != null || tokensOut != null || totalTokens != null;
        }
    }

    enum SettlementState {
        ACTUAL,
        PARTIAL,
        UNKNOWN
    }

    record Settlement(UUID attemptId, BigDecimal costPoints, Usage usage, SettlementState state,
            String providerRequestId, ModelUsagePort.Outcome outcome) {
        public Settlement {
            if (attemptId == null || state == null) {
                throw new IllegalArgumentException("A settlement requires an attempt and state");
            }
            if (costPoints != null && costPoints.signum() < 0) {
                throw new IllegalArgumentException("Settled cost must not be negative");
            }
            usage = usage == null ? Usage.EMPTY : usage;
        }

        public Settlement(UUID attemptId, BigDecimal costPoints, Usage usage, SettlementState state) {
            this(attemptId, costPoints, usage, state, null, ModelUsagePort.Outcome.SUCCEEDED);
        }
    }

    enum ReleaseKind {
        NO_SEND_OR_NO_CHARGE,
        RECOVERY_FAILURE
    }

    record ReleaseBasis(ReleaseKind kind, String proofRef, String reason) {
        public ReleaseBasis {
            if (kind == null || reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("A budget release reason is required");
            }
        }
    }

    record UsageRecord(UUID attemptId, UUID reservationId, String reservationStatus, BigDecimal estimatedCost,
            BigDecimal settledCost, BigDecimal releasedCost, BudgetMode budgetMode, UUID accountId,
            String pricingVersion, Usage inFlightUsage) {
        public UsageRecord(UUID attemptId, UUID reservationId, String reservationStatus, BigDecimal estimatedCost,
                BigDecimal settledCost, BigDecimal releasedCost, BudgetMode budgetMode, UUID accountId,
                String pricingVersion) {
            this(attemptId, reservationId, reservationStatus, estimatedCost, settledCost, releasedCost,
                    budgetMode, accountId, pricingVersion, null);
        }
    }

    Decision authorize(AuthorizationRequest request);

    UsageRecord settle(Settlement settlement);

    void release(UUID attemptId, ReleaseBasis basis);

    /** Return the resulting ledger entry if recovery can settle credible progress instead of releasing. */
    default UsageRecord releaseWithUsage(UUID attemptId, ReleaseBasis basis) {
        release(attemptId, basis);
        return null;
    }

    /** Optional in-flight progress update; implementations that do not support it ignore it. */
    default void updateInFlightUsage(UUID attemptId, long progressSeq, Usage usage) {
        // Progress updates are optional for the currently supported single-request embedding flow.
    }
}
