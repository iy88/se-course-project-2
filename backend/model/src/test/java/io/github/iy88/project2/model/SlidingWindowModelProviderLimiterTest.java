package io.github.iy88.project2.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class SlidingWindowModelProviderLimiterTest {
    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(NOW);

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
            return now.get();
        }

        void advance(Duration duration) {
            now.updateAndGet(value -> value.plus(duration));
        }
    }

    @Test
    void requiresPositiveTokenReservationBeforeAdmission() {
        for (long tokens : new long[] {-1, 0}) {
            assertThatIllegalArgumentException().isThrownBy(() ->
                    new ModelProviderLimiter.PermitRequest(UUID.randomUUID(), "group", "dashscope", "qwen",
                            ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_TITLE, tokens,
                            NOW.plusSeconds(60)));
        }
    }

    @Test
    void enforcesInflightAndTokenLimitsAndReleasesSlot() {
        var clock = new MutableClock();
        var limiter = new SlidingWindowModelProviderLimiter(clock, "group", 100, 1,
                Duration.ofSeconds(5), Duration.ofSeconds(1));
        var callId = UUID.randomUUID();
        var request = new ModelProviderLimiter.PermitRequest(callId, "group", "dashscope", "qwen",
                ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_GENERATION, 40, NOW.plusSeconds(60));

        var first = (ModelProviderLimiter.Permit) limiter.acquire(request);
        assertThat(first.permitRef()).isEqualTo(callId.toString());
        assertThat(first.permitId()).isEqualTo(callId);
        assertThat(first.sendBefore()).isEqualTo(NOW.plusSeconds(1));
        assertThat(limiter.verify(first, NOW)).isTrue();
        assertThat(limiter.verify(first, first.sendBefore())).isFalse();
        var sameCall = (ModelProviderLimiter.Permit) limiter.acquire(request);
        assertThat(sameCall).isEqualTo(first);
        var otherCall = new ModelProviderLimiter.PermitRequest(UUID.randomUUID(), "group", "dashscope", "qwen",
                ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_GENERATION, 40, NOW.plusSeconds(60));
        var denied = (ModelProviderLimiter.Denied) limiter.acquire(otherCall);
        assertThat(denied.reason()).isEqualTo(ModelProviderLimiter.DenialReason.IN_FLIGHT);
        limiter.release(first);
        assertThat(limiter.verify(first, NOW)).isFalse();
        limiter.release(first);
        var second = (ModelProviderLimiter.Permit) limiter.acquire(otherCall);
        assertThat(second).isNotNull();
        limiter.release(second);

        var tokenDenied = limiter.acquire(new ModelProviderLimiter.PermitRequest(UUID.randomUUID(), "group",
                "dashscope", "qwen", ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_TITLE, 40,
                NOW.plusSeconds(60)));
        assertThat(((ModelProviderLimiter.Denied) tokenDenied).reason())
                .isEqualTo(ModelProviderLimiter.DenialReason.TOKEN_LIMIT);

        clock.advance(Duration.ofSeconds(61));
        var afterWindow = (ModelProviderLimiter.Permit) limiter.acquire(new ModelProviderLimiter.PermitRequest(
                UUID.randomUUID(), "group", "dashscope", "qwen", ModelUsagePort.Operation.GENERATION,
                ModelUsagePort.Purpose.QA_GENERATION, 40, NOW.plusSeconds(120)));
        assertThat(afterWindow).isNotNull();
        limiter.release(afterWindow);
    }

    @Test
    void isolatesQuotaPerProviderAndModelWhileSharingSameModelBucket() {
        var clock = new MutableClock();
        var limiter = new SlidingWindowModelProviderLimiter(clock, "group", 100, 5,
                Duration.ofSeconds(5), Duration.ofSeconds(1));
        var modelA = new ModelProviderLimiter.PermitRequest(UUID.randomUUID(), "group", "dashscope", "model-a",
                ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_GENERATION, 40,
                NOW.plusSeconds(60));
        var modelB = new ModelProviderLimiter.PermitRequest(UUID.randomUUID(), "group", "dashscope", "model-b",
                ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_GENERATION, 40,
                NOW.plusSeconds(60));

        var permitA = (ModelProviderLimiter.Permit) limiter.acquire(modelA);
        var sameModelOtherPurpose = new ModelProviderLimiter.PermitRequest(UUID.randomUUID(), "group",
                "dashscope", "model-a", ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_PLAN, 70,
                NOW.plusSeconds(60));
        assertThat(limiter.acquire(sameModelOtherPurpose))
                .isInstanceOfSatisfying(ModelProviderLimiter.Denied.class, denied ->
                        assertThat(denied.reason()).isEqualTo(ModelProviderLimiter.DenialReason.TOKEN_LIMIT));

        var permitB = (ModelProviderLimiter.Permit) limiter.acquire(modelB);
        assertThat(limiter.verify(permitA, NOW)).isTrue();
        assertThat(limiter.verify(permitB, NOW)).isTrue();
        assertThat(permitA.quotaGroup()).isNotEqualTo(permitB.quotaGroup());

        limiter.release(permitA);
        assertThat(limiter.verify(permitB, NOW)).isTrue();
        clock.advance(Duration.ofSeconds(61));
        var sameModelAgain = new ModelProviderLimiter.PermitRequest(UUID.randomUUID(), "group", "dashscope",
                "model-a", ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_GENERATION, 40,
                NOW.plusSeconds(180));
        var nextA = (ModelProviderLimiter.Permit) limiter.acquire(sameModelAgain);
        assertThat(nextA.permitId()).isEqualTo(sameModelAgain.callId());
        var sameModelDifferentProvider = new ModelProviderLimiter.PermitRequest(UUID.randomUUID(), "group",
                "other-provider", "model-b", ModelUsagePort.Operation.GENERATION,
                ModelUsagePort.Purpose.QA_GENERATION, 40, NOW.plusSeconds(180));
        assertThat(limiter.acquire(sameModelDifferentProvider)).isInstanceOf(ModelProviderLimiter.Permit.class);
    }
}
