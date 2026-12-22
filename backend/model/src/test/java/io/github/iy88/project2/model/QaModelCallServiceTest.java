package io.github.iy88.project2.model;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class QaModelCallServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void generationUsesAuthorizationRateSnapshotAndCachePricingOnce() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(new ModelCosting.Rates(new BigDecimal("2"), new BigDecimal("3"),
                new BigDecimal("1")), false);
        var limiter = limiter();
        var service = new QaModelCallService(store, budget, limiter, "group", clock);
        var call = call(ModelUsagePort.Purpose.QA_GENERATION, ModelCosting.GENERATION);
        var invoked = new AtomicInteger();
        QaModelCalls.CallResult result = service.call(call, invocation -> {
            invoked.incrementAndGet();
            assertThat(invocation.callId()).isEqualTo(call.callId());
            return QaModelCalls.ProviderReply.success("req-1", new ModelBudgetPort.Usage(
                    1000L, 500L, 1500L, null, null, null, 100L));
        });

        assertThat(invoked).hasValue(1);
        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.SUCCEEDED);
        assertThat(result.sent()).isTrue();
        assertThat(result.costPoints()).isEqualByComparingTo("0.003400000000");
        assertThat(budget.settlements).hasSize(1);
        assertThat(budget.settlements.getFirst().costPoints()).isEqualByComparingTo("0.003400000000");
        assertThat(store.confirmed).isEqualTo(1);
        assertThat(store.finishedOutcome).isEqualTo(ModelUsagePort.Outcome.SUCCEEDED);
        assertThat(store.cacheHit).isEqualTo(100L);
        assertThat(store.pricingVersion).isEqualTo("pricing-v1");
    }

    @Test
    void budgetDenialReleasesProviderPermitAndNeverInvokesProvider() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, true);
        var limiter = limiter();
        var service = new QaModelCallService(store, budget, limiter, "group", clock);
        var invoked = new AtomicInteger();
        QaModelCalls.CallResult result = service.call(call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY),
                invocation -> {
                    invoked.incrementAndGet();
                    return QaModelCalls.ProviderReply.success("never", ModelBudgetPort.Usage.EMPTY);
                });

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.BUDGET_DENIED);
        assertThat(result.errorCode()).isEqualTo("MODEL_BUDGET_BUDGET_EXCEEDED");
        assertThat(result.sent()).isFalse();
        assertThat(invoked).hasValue(0);
        assertThat(store.preparedCount).isZero();
        assertThat(limiter.activeCount()).isZero();
    }

    @Test
    void callbackFailureWithoutUsageReleasesBudgetAndReportsUnknown() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, false);
        var service = new QaModelCallService(store, budget, limiter(), "group", clock);
        QaModelCalls.CallResult result = service.call(call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY),
                invocation -> {
                    throw new IllegalStateException("transport lost after dispatch");
                });

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.UNKNOWN);
        assertThat(result.sent()).isTrue();
        assertThat(result.errorCode()).isEqualTo("MODEL_PROVIDER_RESULT_UNKNOWN");
        assertThat(store.finishedOutcome).isEqualTo(ModelUsagePort.Outcome.UNKNOWN);
        assertThat(budget.releases).hasSize(1);
        assertThat(budget.releases.getFirst().kind()).isEqualTo(ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE);
    }

    @Test
    void staleTaskExecutionEpochNeverCallsProviderOrBudget() {
        var store = new FakeStore(clock);
        store.stale = true;
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, false);
        var service = new QaModelCallService(store, budget, limiter(), "group", clock);
        var invoked = new AtomicInteger();
        UUID taskId = UUID.randomUUID();
        var base = call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY);
        var call = new QaModelCalls.QaCall(taskId, null, base.callId(), null, 3L, null, null, null, null, null,
                base.provider(), base.model(), base.operation(), base.purpose(), base.actor(),
                base.pricingVersion(), base.rates(), base.estimatedTokens(), base.deadline(), null, null, null);
        QaModelCalls.CallResult result = service.call(call, invocation -> {
            invoked.incrementAndGet();
            return QaModelCalls.ProviderReply.success("never", ModelBudgetPort.Usage.EMPTY);
        });
        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.STALE_EXECUTION);
        assertThat(invoked).hasValue(0);
        assertThat(budget.authorizations).isZero();
    }

    @Test
    void inputRatedCallDropsReportedOutputTokensBeforeSettlement() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(new ModelCosting.Rates(new BigDecimal("2"), BigDecimal.ZERO,
                BigDecimal.ZERO), false);
        var service = new QaModelCallService(store, budget, limiter(), "group", clock);
        QaModelCalls.CallResult result = service.call(call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY),
                invocation -> QaModelCalls.ProviderReply.success("req-1", new ModelBudgetPort.Usage(
                        100L, 50L, 150L, null, null, null, 10L)));

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.SUCCEEDED);
        assertThat(store.finishedTokensOut).isNull();
        assertThat(budget.settlements).hasSize(1);
        assertThat(budget.settlements.getFirst().usage().tokensOut()).isNull();
    }

    @Test
    void permitIdIsCallIdAndRevalidatedBeforeOutbound() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, false);
        var limiter = new RecordingLimiter(true);
        var service = new QaModelCallService(store, budget, limiter, "group", clock);
        var call = call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY);
        var invoked = new AtomicInteger();

        QaModelCalls.CallResult result = service.call(call, invocation -> {
            invoked.incrementAndGet();
            return QaModelCalls.ProviderReply.success("req-1", new ModelBudgetPort.Usage(
                    100L, null, 100L, null, null, null));
        });

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.SUCCEEDED);
        assertThat(invoked).hasValue(1);
        assertThat(limiter.lastRequest.callId()).isEqualTo(call.callId());
        assertThat(limiter.lastPermit.permitRef()).isEqualTo(call.callId().toString());
        assertThat(limiter.verified).isTrue();
        assertThat(limiter.released).containsExactly(call.callId().toString());
    }

    @Test
    void failedPermitVerificationCancelsBeforeDispatchAndReleasesBudget() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, false);
        var limiter = new RecordingLimiter(false);
        var service = new QaModelCallService(store, budget, limiter, "group", clock);
        var call = call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY);
        var invoked = new AtomicInteger();

        QaModelCalls.CallResult result = service.call(call, invocation -> {
            invoked.incrementAndGet();
            return QaModelCalls.ProviderReply.success("never", ModelBudgetPort.Usage.EMPTY);
        });

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.NOT_SENT);
        assertThat(result.errorCode()).isEqualTo("MODEL_PROVIDER_LIMITER_UNAVAILABLE");
        assertThat(invoked).hasValue(0);
        assertThat(store.confirmed).isZero();
        assertThat(budget.releases).hasSize(1);
        assertThat(limiter.released).containsExactly(call.callId().toString());
    }

    @Test
    void sendWindowExpiryAfterAuthorizationCancelsBeforeDispatch() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, false);
        budget.authorizationSendBefore = NOW.minusSeconds(1);
        var limiter = new RecordingLimiter(true);
        var service = new QaModelCallService(store, budget, limiter, "group", clock);
        var call = call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY);
        var invoked = new AtomicInteger();

        QaModelCalls.CallResult result = service.call(call, invocation -> {
            invoked.incrementAndGet();
            return QaModelCalls.ProviderReply.success("never", ModelBudgetPort.Usage.EMPTY);
        });

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.NOT_SENT);
        assertThat(result.errorCode()).isEqualTo("MODEL_SEND_WINDOW_EXPIRED");
        assertThat(invoked).hasValue(0);
        assertThat(store.confirmed).isZero();
        assertThat(budget.releases).hasSize(1);
        assertThat(budget.authorizations).isEqualTo(1);
        assertThat(limiter.released).containsExactly(call.callId().toString());
    }

    private SlidingWindowModelProviderLimiter limiter() {
        return new SlidingWindowModelProviderLimiter(clock, "group", 10, 100_000, 2, Duration.ofSeconds(10));
    }

    private QaModelCalls.QaCall call(ModelUsagePort.Purpose purpose, ModelCosting.Rates rates) {
        return new QaModelCalls.QaCall(UUID.randomUUID(), "dashscope", "qwen", ModelUsagePort.Operation.GENERATION,
                purpose, ModelBudgetPort.Actor.account(UUID.randomUUID()), "pricing-v1", rates, 100L,
                NOW.plusSeconds(60));
    }

    private static final class FakeBudget implements ModelBudgetPort {
        private final ModelCosting.Rates snapshot;
        private final boolean deny;
        private final List<Settlement> settlements = new ArrayList<>();
        private final List<ReleaseBasis> releases = new ArrayList<>();
        private int authorizations;
        private Instant authorizationSendBefore;

        private FakeBudget(ModelCosting.Rates snapshot, boolean deny) {
            this.snapshot = snapshot;
            this.deny = deny;
        }

        @Override
        public Decision authorize(AuthorizationRequest request) {
            authorizations++;
            if (deny) {
                return new Denied(DenialReason.BUDGET_EXCEEDED, Set.of(WindowType.SEVEN_DAY),
                        request.deadline().plusSeconds(30));
            }
            return new Authorized(new Authorization(request.attemptId(), BudgetMode.STUDENT_OR_TEACHER, false,
                    request.actor().accountId(), request.pricingVersion(), UUID.randomUUID(), 1L, 1L, 1L,
                    null, null, new BigDecimal("0.01"), NOW,
                    authorizationSendBefore == null ? request.sendBefore() : authorizationSendBefore, snapshot));
        }

        @Override
        public UsageRecord settle(Settlement settlement) {
            settlements.add(settlement);
            return null;
        }

        @Override
        public void release(UUID attemptId, ReleaseBasis basis) {
            releases.add(basis);
        }
    }

    private static final class FakeStore implements ModelAttemptStore {
        private final Clock clock;
        private boolean stale;
        private int preparedCount;
        private int confirmed;
        private Long cacheHit;
        private Long finishedTokensOut;
        private String pricingVersion;
        private ModelUsagePort.Outcome finishedOutcome;

        private FakeStore(Clock clock) {
            this.clock = clock;
        }

        @Override
        public ModelBudgetPort.Authorization prepareAuthorized(PreparedCall call,
                ModelBudgetPort.AuthorizationRequest request, ModelBudgetPort budget) {
            if (stale) {
                throw new ModelCallRejectedException(ModelCallRejectedException.Code.STALE_EXECUTION, null);
            }
            ModelBudgetPort.Decision decision = budget.authorize(request);
            if (!(decision instanceof ModelBudgetPort.Authorized authorized)) {
                throw new ModelCallRejectedException(ModelCallRejectedException.Code.BUDGET_DENIED, decision);
            }
            preparedCount++;
            pricingVersion = authorized.authorization().pricingVersion();
            return authorized.authorization();
        }

        @Override
        public boolean confirmDispatch(UUID callId, Instant now) {
            confirmed++;
            return true;
        }

        @Override
        public boolean finishSettled(UUID callId, ModelUsagePort.Outcome outcome, Instant endedAt, Long latencyMs,
                Long tokensIn, Long tokensOut, Long totalTokens, Long cacheHitInputTokens,
                String providerRequestId, String errorCode, BigDecimal actualCost, ModelBudgetPort budget,
                ModelBudgetPort.Settlement settlement) {
            finishedOutcome = outcome;
            cacheHit = cacheHitInputTokens;
            finishedTokensOut = tokensOut;
            if (settlement != null) {
                budget.settle(settlement);
            }
            return true;
        }

        @Override
        public boolean finishReleased(UUID callId, ModelUsagePort.Outcome outcome, Instant endedAt, Long latencyMs,
                Long tokensIn, Long tokensOut, Long totalTokens, Long cacheHitInputTokens,
                String providerRequestId, String errorCode, BigDecimal actualCost, ModelBudgetPort budget,
                ModelBudgetPort.ReleaseBasis basis) {
            finishedOutcome = outcome;
            cacheHit = cacheHitInputTokens;
            finishedTokensOut = tokensOut;
            if (basis != null) {
                budget.release(callId, basis);
            }
            return true;
        }

        @Override
        public void notSent(UUID callId, Instant endedAt, Long latencyMs, String errorCode, ModelBudgetPort budget,
                ModelBudgetPort.ReleaseBasis basis) {
            if (basis != null) {
                budget.release(callId, basis);
            }
        }

        @Override
        public int recoverExpired(Instant now, Duration grace, ModelBudgetPort budget) {
            return 0;
        }
    }

    private static final class RecordingLimiter implements ModelProviderLimiter {
        private final boolean valid;
        private PermitRequest lastRequest;
        private Permit lastPermit;
        private boolean verified;
        private final List<String> released = new ArrayList<>();

        private RecordingLimiter(boolean valid) {
            this.valid = valid;
        }

        @Override
        public Decision acquire(PermitRequest request) {
            lastRequest = request;
            lastPermit = Permit.of(request.callId(), request.quotaGroup(), NOW, NOW.plusSeconds(1),
                    NOW.plusSeconds(5));
            return lastPermit;
        }

        @Override
        public boolean verify(Permit permit, Instant now) {
            verified = true;
            return valid;
        }

        @Override
        public void release(String permitRef) {
            released.add(permitRef);
        }
    }
}
