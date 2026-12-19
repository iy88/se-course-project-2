package io.github.iy88.project2.model;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZoneId;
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
    void enforcesInflightRateAndTokenLimitsAndReleasesSlot() {
        var clock = new MutableClock();
        var limiter = new SlidingWindowModelProviderLimiter(clock, "group", 5, 100, 1,
                Duration.ofSeconds(5));
        var request = new ModelProviderLimiter.PermitRequest("group", "dashscope", "qwen",
                ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_GENERATION, 40, NOW.plusSeconds(60));

        var first = (ModelProviderLimiter.Permit) limiter.acquire(request);
        assertThat(first.sendBefore()).isEqualTo(NOW.plusSeconds(1));
        assertThat(limiter.acquire(request)).isInstanceOf(ModelProviderLimiter.Denied.class);
        limiter.release(first.permitRef());
        var second = (ModelProviderLimiter.Permit) limiter.acquire(request);
        assertThat(second).isNotNull();
        limiter.release(second.permitRef());

        var tokenDenied = limiter.acquire(new ModelProviderLimiter.PermitRequest("group", "dashscope", "qwen",
                ModelUsagePort.Operation.EMBEDDING, ModelUsagePort.Purpose.QA_QUERY, 40, NOW.plusSeconds(60)));
        assertThat(((ModelProviderLimiter.Denied) tokenDenied).reason())
                .isEqualTo(ModelProviderLimiter.DenialReason.TOKEN_LIMIT);

        clock.advance(Duration.ofSeconds(61));
        var afterWindow = (ModelProviderLimiter.Permit) limiter.acquire(request);
        assertThat(afterWindow).isNotNull();
        limiter.release(afterWindow.permitRef());
    }
}
