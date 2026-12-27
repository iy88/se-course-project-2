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
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class QaModelCallServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void liveDispatchRenewsWithoutReauthorizingOrDoubleCharging() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(ModelCosting.GENERATION, false);
        var service = new QaModelCallService(store, budget, limiter(), "group", clock, Duration.ofSeconds(90),
                Duration.ofMillis(300), Duration.ofSeconds(3));
        var call = call(ModelUsagePort.Purpose.QA_GENERATION, ModelCosting.GENERATION);
        var result = service.call(call, invocation -> {
            invocation.verifySendWindow();
            assertThat(store.heartbeats.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            invocation.progress();
            return QaModelCalls.ProviderReply.success("lease-test", new ModelBudgetPort.Usage(
                    10L, 5L, 15L, null, null, null, null));
        });
        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.SUCCEEDED);
        assertThat(store.confirmed).isEqualTo(1);
        assertThat(budget.settlements).hasSize(1);
    }

    @Test
    void generationUsesAuthorizationRateSnapshotAndCachePricingOnce() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(new ModelCosting.Rates(new BigDecimal("2"), new BigDecimal("3"),
                new BigDecimal("1")), false);
        var limiter = limiter();
        var service = service(store, budget, limiter, "group", clock);
        var call = call(ModelUsagePort.Purpose.QA_GENERATION, ModelCosting.GENERATION);
        var invoked = new AtomicInteger();
        QaModelCalls.CallResult result = service.call(call, invocation -> {
            invocation.verifySendWindow();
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
    void waitingForAdmissionIsOutsideTheAttemptAndCreditReservation() {
        var time = new MutableClock(NOW);
        var store = new FakeStore(time);
        var budget = new FakeBudget(ModelCosting.GENERATION, false);
        var limiter = new RecordingLimiter(true);
        limiter.beforeGrant = () -> {
            assertThat(store.preparedCount).isZero();
            assertThat(budget.authorizations).isZero();
            time.set(NOW.plusSeconds(9));
        };
        limiter.grantedAt = NOW.plusSeconds(9);
        var service = service(store, budget, limiter, "group", time);
        var call = call(ModelUsagePort.Purpose.QA_GENERATION, ModelCosting.GENERATION);
        var result = service.call(call, invocation -> {
            invocation.verifySendWindow();
            return QaModelCalls.ProviderReply.success("test", new ModelBudgetPort.Usage(
                    100L, 50L, 150L, null, null, null, null));
        });
        assertThat(result.succeeded()).isTrue();
        assertThat(store.preparedAt).isEqualTo(NOW.plusSeconds(9));
        assertThat(limiter.actualTokens).isEqualTo(150L);
        assertThat(budget.authorizations).isOne();
        assertThat(budget.settlements).hasSize(1);
    }

    @Test
    void throttledAndIncompleteRepliesKeepTheOriginalEstimate() {
        var limiter = new RecordingLimiter(true);
        var service = service(new FakeStore(clock), new FakeBudget(ModelCosting.GENERATION, false),
                limiter, "group", clock);
        service.call(call(ModelUsagePort.Purpose.QA_GENERATION, ModelCosting.GENERATION), invocation -> {
            invocation.verifySendWindow();
            return QaModelCalls.ProviderReply.failure("GENERATION_RATE_LIMITED", true);
        });
        assertThat(limiter.throttled).isTrue();
        assertThat(limiter.actualTokens).isNull();
        assertThat(limiter.released).containsExactly(limiter.lastPermit.permitRef());
        service.call(call(ModelUsagePort.Purpose.QA_GENERATION, ModelCosting.GENERATION), invocation -> {
            invocation.verifySendWindow();
            return QaModelCalls.ProviderReply.success("partial",
                    new ModelBudgetPort.Usage(12L, null, null, null, null, null));
        });
        assertThat(limiter.throttled).isFalse();
        assertThat(limiter.actualTokens).isNull();
    }

    @Test
    void anUnknownOutcomeIsNotEvidenceOfThrottling() {
        var limiter = new RecordingLimiter(true);
        var service = service(new FakeStore(clock), new FakeBudget(ModelCosting.GENERATION, false),
                limiter, "group", clock);
        var result = service.call(call(ModelUsagePort.Purpose.QA_GENERATION, ModelCosting.GENERATION), invocation -> {
            invocation.verifySendWindow();
            return QaModelCalls.ProviderReply.unknown("GENERATION_RATE_LIMITED");
        });
        assertThat(result.retryable()).isFalse();
        assertThat(limiter.throttled).isFalse();
        assertThat(limiter.actualTokens).isNull();
        assertThat(limiter.released).containsExactly(limiter.lastPermit.permitRef());
    }

    @Test
    void inconsistentGenerationTotalsCannotReturnTokensToTheSharedWindow() {
        var limiter = new RecordingLimiter(true);
        var service = service(new FakeStore(clock), new FakeBudget(ModelCosting.GENERATION, false),
                limiter, "group", clock);
        service.call(call(ModelUsagePort.Purpose.QA_GENERATION, ModelCosting.GENERATION), invocation -> {
            invocation.verifySendWindow();
            return QaModelCalls.ProviderReply.success("inconsistent",
                    new ModelBudgetPort.Usage(100L, 50L, 101L, null, null, null));
        });
        assertThat(limiter.released).hasSize(1);
        assertThat(limiter.actualTokens).isNull();
    }

    @Test
    void expiredDeadlineWhileWaitingCannotAuthorizeOrDispatch() {
        var time = new MutableClock(NOW);
        var store = new FakeStore(time);
        var budget = new FakeBudget(ModelCosting.GENERATION, false);
        var limiter = new RecordingLimiter(true);
        limiter.beforeGrant = () -> time.set(NOW.plusSeconds(60));
        limiter.grantedAt = NOW.plusSeconds(60);
        var service = service(store, budget, limiter, "group", time);
        var call = call(ModelUsagePort.Purpose.QA_GENERATION, ModelCosting.GENERATION);
        var result = service.call(call, invocation -> {
            throw new AssertionError("An expired call cannot dispatch");
        });
        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.NOT_SENT);
        assertThat(limiter.released).containsExactly(call.callId().toString());
        assertThat(store.preparedCount).isZero();
        assertThat(budget.authorizations).isZero();
    }

    @Test
    void generationRegistersTheClaimedTaskBeforeDispatch() {
        var store = new FakeStore(clock);
        var service = service(store, new FakeBudget(ModelCosting.GENERATION, false),
                limiter(), "group", clock);
        UUID generationId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        UUID answerId = UUID.randomUUID();
        var call = new QaModelCalls.QaCall(taskId, itemId, UUID.randomUUID(), null, 3L, answerId,
                UUID.randomUUID(), "qa", generationId.toString(), "GENERATE", "dashscope", "qwen",
                ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_GENERATION,
                ModelBudgetPort.Actor.account(UUID.randomUUID()), "pricing-v1", ModelCosting.GENERATION,
                100L, NOW.plusSeconds(30), "qa:" + generationId + ":generate:3", 1, null);
        var receipt = new ModelCompletionReceipt(generationId, taskId, UUID.randomUUID(), 3L, 1L);

        var result = service.callStreamingTask(call, invocation -> {
            assertThat(store.streamingTask.id()).isEqualTo(taskId);
            assertThat(store.streamingTask.executionEpoch()).isEqualTo(3L);
            assertThat(store.streamingTask.state()).isEqualTo(ModelTask.State.RUNNING);
            assertThat(store.streamingTask.items()).singleElement().satisfies(item -> {
                assertThat(item.id()).isEqualTo(itemId);
                assertThat(item.inputRef()).isEqualTo(answerId.toString());
            });
            invocation.verifySendWindow();
            return new QaModelCalls.ProviderReply(true, ModelBudgetPort.Usage.EMPTY, "test", null,
                    false, false, receipt);
        });

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.SUCCEEDED);
        assertThat(store.confirmed).isOne();
    }

    @Test
    void budgetDenialReleasesProviderPermitAndNeverInvokesProvider() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, true);
        var limiter = limiter();
        var service = service(store, budget, limiter, "group", clock);
        var invoked = new AtomicInteger();
        QaModelCalls.CallResult result = service.call(call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY),
                invocation -> {
                    invoked.incrementAndGet();
                    return QaModelCalls.ProviderReply.success("never", ModelBudgetPort.Usage.EMPTY);
                });

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.BUDGET_DENIED);
        assertThat(result.errorCode()).isEqualTo("MODEL_BUDGET_EXCEEDED");
        assertThat(result.sent()).isFalse();
        assertThat(invoked).hasValue(0);
        assertThat(store.preparedCount).isZero();
        assertThat(limiter.activeCount()).isZero();
    }

    @Test
    void callbackFailureWithoutUsageSettlesAsUnknown() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, false);
        var service = service(store, budget, limiter(), "group", clock);
        QaModelCalls.CallResult result = service.call(call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY),
                invocation -> {
                    invocation.verifySendWindow();
                    throw new IllegalStateException("transport lost after dispatch");
                });

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.UNKNOWN);
        assertThat(result.sent()).isTrue();
        assertThat(result.errorCode()).isEqualTo("MODEL_PROVIDER_RESULT_UNKNOWN");
        assertThat(store.finishedOutcome).isEqualTo(ModelUsagePort.Outcome.UNKNOWN);
        assertThat(budget.releases).isEmpty();
        assertThat(budget.settlements).singleElement().satisfies(settlement -> {
            assertThat(settlement.state()).isEqualTo(ModelBudgetPort.SettlementState.UNKNOWN);
            assertThat(settlement.costPoints()).isNull();
            assertThat(settlement.outcome()).isEqualTo(ModelUsagePort.Outcome.UNKNOWN);
        });
    }

    @Test
    void successfulGenerationWithoutPriceableBreakdownPreservesReceiptAndUnknownCost() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(ModelCosting.GENERATION, false);
        var service = service(store, budget, limiter(), "group", clock);
        var totalOnly = new ModelBudgetPort.Usage(null, null, 42L, null, null, null);

        var result = service.call(call(ModelUsagePort.Purpose.QA_GENERATION, ModelCosting.GENERATION),
                invocation -> {
                    invocation.verifySendWindow();
                    return QaModelCalls.ProviderReply.success("provider-id", totalOnly);
                });

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.SUCCEEDED);
        assertThat(result.costPoints()).isNull();
        assertThat(budget.releases).isEmpty();
        assertThat(budget.settlements).singleElement().satisfies(settlement -> {
            assertThat(settlement.state()).isEqualTo(ModelBudgetPort.SettlementState.UNKNOWN);
            assertThat(settlement.usage()).isEqualTo(totalOnly);
            assertThat(settlement.providerRequestId()).isEqualTo("provider-id");
        });
    }

    @Test
    void staleTaskExecutionEpochNeverCallsProviderOrBudget() {
        var store = new FakeStore(clock);
        store.stale = true;
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, false);
        var service = service(store, budget, limiter(), "group", clock);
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
        var service = service(store, budget, limiter(), "group", clock);
        QaModelCalls.CallResult result = service.call(call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY),
                invocation -> {
                    invocation.verifySendWindow();
                    return QaModelCalls.ProviderReply.success("req-1", new ModelBudgetPort.Usage(
                            100L, 50L, 150L, null, null, null, 10L));
                });

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.SUCCEEDED);
        assertThat(store.finishedTokensOut).isNull();
        assertThat(budget.settlements).hasSize(1);
        assertThat(budget.settlements.getFirst().usage().tokensOut()).isNull();
    }

    @Test
    void pricesCacheHitSubsetSeparatelyFromRegularInputAndOutput() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(new ModelCosting.Rates(new BigDecimal("100"), new BigDecimal("337.5"),
                new BigDecimal("25")), false);
        var service = service(store, budget, limiter(), "group", clock);
        var call = call(ModelUsagePort.Purpose.QA_GENERATION, ModelCosting.GENERATION);

        QaModelCalls.CallResult result = service.call(call, invocation -> {
            invocation.verifySendWindow();
            return QaModelCalls.ProviderReply.success("req-cache", new ModelBudgetPort.Usage(
                    1000L, 100L, 1100L, null, null, null, 200L));
        });

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.SUCCEEDED);
        assertThat(result.costPoints()).isEqualByComparingTo("0.118750000000");
        assertThat(budget.settlements).singleElement()
                .satisfies(settlement -> assertThat(settlement.costPoints())
                        .isEqualByComparingTo("0.118750000000"));
        assertThat(store.cacheHit).isEqualTo(200L);
        assertThat(store.finishedTokensIn).isEqualTo(1000L);
        assertThat(store.finishedTokensOut).isEqualTo(100L);
    }

    @Test
    void permitIdIsCallIdAndRevalidatedBeforeOutbound() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, false);
        var limiter = new RecordingLimiter(true);
        var service = service(store, budget, limiter, "group", clock);
        var call = call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY);
        var invoked = new AtomicInteger();

        QaModelCalls.CallResult result = service.call(call, invocation -> {
            invocation.verifySendWindow();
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
    void callbackRejectionBeforeDispatchLeavesUnsentAndReleasesBudget() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, false);
        var limiter = new RecordingLimiter(true);
        var service = service(store, budget, limiter, "group", clock);
        var call = call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY);

        QaModelCalls.CallResult result = service.call(call, invocation -> {
            throw new IllegalStateException("pre-send check rejected");
        });

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.NOT_SENT);
        assertThat(result.sent()).isFalse();
        assertThat(result.providerInvoked()).isFalse();
        assertThat(store.confirmed).isZero();
        assertThat(store.notSentCount).isEqualTo(1);
        assertThat(store.finishedOutcome).isNull();
        assertThat(budget.settlements).isEmpty();
        assertThat(budget.releases).hasSize(1);
        assertThat(budget.releases.getFirst().kind()).isEqualTo(ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE);
        assertThat(limiter.released).containsExactly(call.callId().toString());
    }

    @Test
    void aCommittedClaimCannotDispatchAfterExpiryOrLostPermit() {
        for (boolean expired : List.of(true, false)) {
            var time = new MutableClock(NOW);
            var store = new FakeStore(time);
            var budget = new FakeBudget(ModelCosting.GENERATION, false);
            var admission = new RecordingLimiter(true);
            store.onConfirmation = () -> {
                if (expired) {
                    time.set(NOW.plusSeconds(1));
                } else {
                    admission.valid = false;
                }
            };
            var service = service(store, budget, admission, "group", time);
            var invoked = new AtomicInteger();
            var result = service.call(call(ModelUsagePort.Purpose.QA_GENERATION, ModelCosting.GENERATION), attempt -> {
                attempt.verifySendWindow();
                invoked.incrementAndGet();
                return QaModelCalls.ProviderReply.unknown("UNEXPECTED");
            });
            assertThat(invoked).hasValue(0);
            assertThat(store.confirmed).isOne();
            assertThat(store.notSentCount).isOne();
            assertThat(result.state()).isEqualTo(QaModelCalls.CallState.NOT_SENT);
            assertThat(budget.releases).hasSize(1);
            assertThat(budget.settlements).isEmpty();
        }
    }

    @Test
    void finalSendWindowCheckRejectsBeforeDispatchWithoutSentRecord() {
        var clock = new MutableClock(NOW);
        var store = new FakeStore(clock);
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, false);
        var limiter = new SlidingWindowModelProviderLimiter(clock, "group", 100_000, 2,
                Duration.ofSeconds(10), Duration.ofSeconds(1));
        var service = service(store, budget, limiter, "group", clock);
        var call = call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY);

        QaModelCalls.CallResult result = service.call(call, invocation -> {
            clock.set(NOW.plusSeconds(2));
            invocation.verifySendWindow();
            return QaModelCalls.ProviderReply.success("never", ModelBudgetPort.Usage.EMPTY);
        });

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.NOT_SENT);
        assertThat(result.errorCode()).isEqualTo("MODEL_SEND_WINDOW_EXPIRED");
        assertThat(result.sent()).isFalse();
        assertThat(store.confirmed).isZero();
        assertThat(store.notSentCount).isEqualTo(1);
        assertThat(store.notSentError).isEqualTo("MODEL_SEND_WINDOW_EXPIRED");
        assertThat(budget.releases).hasSize(1);
        assertThat(limiter.activeCount()).isZero();
    }

    @Test
    void confirmDispatchRefusalFinalizesNotSentAndReleasesBudget() {
        var store = new FakeStore(clock);
        store.confirmResult = false;
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, false);
        var limiter = new RecordingLimiter(true);
        var service = service(store, budget, limiter, "group", clock);
        var call = call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY);
        var invoked = new AtomicInteger();

        QaModelCalls.CallResult result = service.call(call, invocation -> {
            invocation.verifySendWindow();
            invoked.incrementAndGet();
            return QaModelCalls.ProviderReply.success("never", ModelBudgetPort.Usage.EMPTY);
        });

        assertThat(invoked).hasValue(0);
        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.NOT_SENT);
        assertThat(result.errorCode()).isEqualTo("MODEL_DISPATCH_NOT_CONFIRMED");
        assertThat(result.sent()).isFalse();
        assertThat(store.confirmed).isEqualTo(1);
        assertThat(store.notSentCount).isEqualTo(1);
        assertThat(store.finishedOutcome).isNull();
        assertThat(budget.releases).hasSize(1);
        assertThat(limiter.released).containsExactly(call.callId().toString());
    }

    @Test
    void confirmDispatchExceptionIsIndeterminateWithoutCallingProvider() {
        var store = new FakeStore(clock);
        store.confirmThrows = true;
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, false);
        var limiter = new RecordingLimiter(true);
        var service = service(store, budget, limiter, "group", clock);
        var call = call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY);
        var invoked = new AtomicInteger();

        QaModelCalls.CallResult result = service.call(call, invocation -> {
            invocation.verifySendWindow();
            invoked.incrementAndGet();
            return QaModelCalls.ProviderReply.success("never", ModelBudgetPort.Usage.EMPTY);
        });

        assertThat(invoked).hasValue(0);
        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.UNKNOWN);
        assertThat(result.errorCode()).isEqualTo("MODEL_DISPATCH_UNCONFIRMED");
        assertThat(result.sent()).isFalse();
        assertThat(result.providerInvoked()).isFalse();
        assertThat(store.confirmed).isEqualTo(1);
        assertThat(store.notSentCount).isEqualTo(1);
        assertThat(store.finishedOutcome).isNull();
        assertThat(budget.releases).hasSize(1);
        assertThat(limiter.released).containsExactly(call.callId().toString());
    }

    @Test
    void missingAuthorizationRateSnapshotFallsBackToCallRates() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(null, false);
        var service = service(store, budget, limiter(), "group", clock);
        var call = call(ModelUsagePort.Purpose.QA_GENERATION, ModelCosting.GENERATION);

        QaModelCalls.CallResult result = service.call(call, invocation -> {
            invocation.verifySendWindow();
            return QaModelCalls.ProviderReply.success("req-1", new ModelBudgetPort.Usage(
                    1000L, 500L, 1500L, null, null, null, 100L));
        });

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.SUCCEEDED);
        assertThat(result.costPoints()).isEqualByComparingTo("0.001500000000");
        assertThat(budget.settlements).hasSize(1);
        assertThat(budget.settlements.getFirst().costPoints()).isEqualByComparingTo("0.001500000000");
    }

    @Test
    void conservativeEstimateStaysUntilTerminalSettlementWithoutInventedProgress() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, false);
        var service = service(store, budget, limiter(), "group", clock);
        var call = call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY);
        var progressDuringCall = new AtomicInteger(-1);

        QaModelCalls.CallResult result = service.call(call, invocation -> {
            invocation.verifySendWindow();
            progressDuringCall.set(budget.inFlightUpdates);
            return QaModelCalls.ProviderReply.success("req-1", new ModelBudgetPort.Usage(
                    100L, null, 100L, null, null, null));
        });

        assertThat(progressDuringCall).hasValue(0);
        assertThat(budget.inFlightUpdates).isZero();
        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.SUCCEEDED);
        assertThat(budget.settlements).hasSize(1);
    }

    @Test
    void callbackMustConfirmSendWindowBeforeReturningReply() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, false);
        var service = service(store, budget, limiter(), "group", clock);
        var call = call(ModelUsagePort.Purpose.QA_QUERY, ModelCosting.INPUT_ONLY);

        QaModelCalls.CallResult result = service.call(call, invocation ->
                QaModelCalls.ProviderReply.success("req-1", new ModelBudgetPort.Usage(
                        100L, null, 100L, null, null, null)));

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.NOT_SENT);
        assertThat(result.errorCode()).isEqualTo("MODEL_DISPATCH_NOT_CONFIRMED");
        assertThat(store.confirmed).isZero();
        assertThat(store.notSentCount).isEqualTo(1);
        assertThat(result.sent()).isFalse();
    }

    @Test
    void failedPermitVerificationCancelsBeforeDispatchAndReleasesBudget() {
        var store = new FakeStore(clock);
        var budget = new FakeBudget(ModelCosting.INPUT_ONLY, false);
        var limiter = new RecordingLimiter(false);
        var service = service(store, budget, limiter, "group", clock);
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
        var service = service(store, budget, limiter, "group", clock);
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

    private static QaModelCallService service(ModelAttemptStore store, ModelBudgetPort budget,
            ModelProviderLimiter limiter, String group, Clock clock) {
        return new QaModelCallService(store, budget, limiter, group, clock,
                Duration.ofSeconds(60), Duration.ofSeconds(60), Duration.ofMinutes(3));
    }

    private SlidingWindowModelProviderLimiter limiter() {
        return new SlidingWindowModelProviderLimiter(clock, "group", 100_000, 2,
                Duration.ofSeconds(10), Duration.ofSeconds(1));
    }

    private QaModelCalls.QaCall call(ModelUsagePort.Purpose purpose, ModelCosting.Rates rates) {
        return new QaModelCalls.QaCall(null, null, UUID.randomUUID(), null, 0L, null, null, null, null,
                null, "dashscope", "qwen", ModelUsagePort.Operation.GENERATION, purpose,
                ModelBudgetPort.Actor.account(UUID.randomUUID()), "pricing-v1", rates, 100L,
                NOW.plusSeconds(60), null, null, null);
    }

    private static final class FakeBudget implements ModelBudgetPort {
        private final ModelCosting.Rates snapshot;
        private final boolean deny;
        private final List<Settlement> settlements = new ArrayList<>();
        private final List<ReleaseBasis> releases = new ArrayList<>();
        private int authorizations;
        private int inFlightUpdates;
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

        @Override
        public void updateInFlightUsage(UUID attemptId, long progressSeq, Usage usage) {
            inFlightUpdates++;
        }
    }

    private static final class FakeStore implements ModelAttemptStore {
        private Runnable onConfirmation = () -> { };
        private final Clock clock;
        private final java.util.concurrent.CountDownLatch heartbeats = new java.util.concurrent.CountDownLatch(2);

        @Override
        public boolean renew(UUID callId, Instant now, Instant until) {
            heartbeats.countDown();
            return until.isAfter(now);
        }

        private boolean stale;
        private ModelTask streamingTask;
        private boolean confirmResult = true;
        private boolean confirmThrows;
        private int preparedCount;
        private Instant preparedAt;
        private int confirmed;
        private int notSentCount;
        private String notSentError;
        private Long finishedTokensIn;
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
            preparedAt = call.startedAt();
            preparedCount++;
            pricingVersion = authorized.authorization().pricingVersion();
            return authorized.authorization();
        }

        @Override
        public ModelBudgetPort.Authorization prepareStreamingTaskAuthorized(ModelTask task, PreparedCall call,
                ModelBudgetPort.AuthorizationRequest request, ModelBudgetPort budget) {
            streamingTask = task;
            return prepareAuthorized(call, request, budget);
        }

        @Override
        public boolean confirmDispatch(UUID callId, java.time.Clock clock) {
            confirmed++;
            onConfirmation.run();
            if (confirmThrows) {
                throw new IllegalStateException("dispatch confirmation lost");
            }
            return confirmResult;
        }

        @Override
        public Optional<ModelBudgetPort.Settlement> finishSettled(ModelBudgetPort.Settlement terminal,
                Instant endedAt, Long latencyMs, String errorCode, ModelBudgetPort budget, boolean exempt,
                ModelCompletionReceipt completionReceipt) {
            finishedOutcome = terminal.outcome();
            finishedTokensIn = terminal.usage().tokensIn();
            cacheHit = terminal.usage().cacheHitTokens();
            finishedTokensOut = terminal.usage().tokensOut();
            if (!exempt) {
                budget.settle(terminal);
            }
            return Optional.of(terminal);
        }

        @Override
        public boolean recordCompletionReceipt(ModelCompletionReceipt receipt) {
            return true;
        }

        @Override
        public Optional<ModelCompletionReceipt> findCompletionReceipt(UUID taskId) {
            return Optional.empty();
        }

        @Override
        public Optional<ModelCompletionReceipt> findLatestCompletionReceipt(UUID generationId) {
            return Optional.empty();
        }

        @Override
        public void notSent(UUID callId, boolean confirmedLocally, Instant endedAt, Long latencyMs, String errorCode,
            ModelBudgetPort budget,
                ModelBudgetPort.ReleaseBasis basis) {
            notSentCount++;
            notSentError = errorCode;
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
        private boolean valid;
        private Runnable beforeGrant = () -> { };
        private Instant grantedAt = NOW;
        private Long actualTokens;
        private boolean throttled;
        private PermitRequest lastRequest;
        private Permit lastPermit;
        private boolean verified;
        private final List<String> released = new ArrayList<>();

        private RecordingLimiter(boolean valid) {
            this.valid = valid;
        }

        @Override
        public Decision acquireWhenReady(PermitRequest request) {
            beforeGrant.run();
            return acquire(request);
        }

        @Override
        public Decision acquire(PermitRequest request) {
            lastRequest = request;
            lastPermit = Permit.of(request.callId(), request.quotaGroup(), grantedAt, grantedAt.plusSeconds(1),
                    grantedAt.plusSeconds(5));
            return lastPermit;
        }

        @Override
        public boolean verify(Permit permit, Instant now) {
            verified = true;
            return valid;
        }

        @Override
        public void release(Permit permit, Long actual, boolean limited) {
            actualTokens = actual;
            throttled = limited;
            released.add(permit.permitRef());
        }

        @Override
        public boolean renew(Permit permit) {
            return valid;
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        void set(Instant value) {
            now = value;
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
