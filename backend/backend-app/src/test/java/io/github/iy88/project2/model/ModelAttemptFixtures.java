package io.github.iy88.project2.model;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

final class ModelAttemptFixtures {
    static final ModelCosting.Rates SNAPSHOT_RATES = new ModelCosting.Rates(
            new BigDecimal("2"), new BigDecimal("3"), new BigDecimal("1"));

    private ModelAttemptFixtures() {
    }

    static final class RecordingBudget implements ModelBudgetPort {
        record ReleaseCall(UUID attemptId, ReleaseBasis basis) { }

        private final Clock clock;
        final List<AuthorizationRequest> authorizationRequests = new ArrayList<>();
        final List<Settlement> settlements = new ArrayList<>();
        final List<ReleaseCall> releases = new ArrayList<>();
        volatile boolean failNextRelease;

        RecordingBudget(Clock clock) {
            this.clock = clock;
        }

        void reset() {
            authorizationRequests.clear();
            settlements.clear();
            releases.clear();
            failNextRelease = false;
        }

        @Override
        public Decision authorize(AuthorizationRequest request) {
            authorizationRequests.add(request);
            Instant now = clock.instant();
            return new Authorized(new Authorization(request.attemptId(), BudgetMode.STUDENT_OR_TEACHER, false,
                    request.actor().accountId(), request.pricingVersion(), UUID.randomUUID(), 1L, 1L, 1L,
                    null, null, request.estimatedCost(), now, request.sendBefore(), SNAPSHOT_RATES));
        }

        @Override
        public UsageRecord settle(Settlement settlement) {
            settlements.add(settlement);
            return null;
        }

        @Override
        public void release(UUID attemptId, ReleaseBasis basis) {
            if (failNextRelease) {
                failNextRelease = false;
                throw new IllegalStateException("release rollback");
            }
            releases.add(new ReleaseCall(attemptId, basis));
        }
    }

    static final class RecordingProvider implements QaModelCalls.ProviderCallback {
        final List<QaModelCalls.ProviderInvocation> invocations = new ArrayList<>();
        private Function<QaModelCalls.ProviderInvocation, QaModelCalls.ProviderReply> handler =
                invocation -> QaModelCalls.ProviderReply.success("unexpected", ModelBudgetPort.Usage.EMPTY);

        void reset() {
            invocations.clear();
            handler = invocation -> QaModelCalls.ProviderReply.success("unexpected", ModelBudgetPort.Usage.EMPTY);
        }

        void respond(Function<QaModelCalls.ProviderInvocation, QaModelCalls.ProviderReply> next) {
            handler = next;
        }

        @Override
        public QaModelCalls.ProviderReply invoke(QaModelCalls.ProviderInvocation invocation) {
            invocations.add(invocation);
            return handler.apply(invocation);
        }
    }

    static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void reset(Instant value) {
            now = value;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
