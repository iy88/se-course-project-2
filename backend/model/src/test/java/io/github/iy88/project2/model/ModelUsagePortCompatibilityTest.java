package io.github.iy88.project2.model;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelUsagePortCompatibilityTest {
    @Test
    void keepsI02RecordConstructorsAndAddsQaFacts() {
        Instant started = Instant.parse("2026-12-08T10:00:00Z");
        var attempt = new ModelUsagePort.Attempt(UUID.randomUUID(), "dashscope", "embedding",
                ModelUsagePort.Operation.EMBEDDING, ModelUsagePort.Purpose.QA_QUERY, started,
                ModelUsagePort.Outcome.SUCCEEDED, 5L, 1, null, 10L, null, 10L, "req", null, null);
        assertThat(attempt.sent()).isTrue();
        assertThat(attempt.cacheHitInputTokens()).isNull();
        assertThat(ModelUsagePort.Purpose.valueOf("QA_GENERATION")).isEqualTo(
                ModelUsagePort.Purpose.QA_GENERATION);
        assertThat(ModelUsagePort.Purpose.valueOf("QA_PLAN")).isNotNull();
        assertThat(ModelUsagePort.Purpose.valueOf("QA_RERANK")).isNotNull();
        var totals = new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 10, 0, 10, 0);
        assertThat(totals.cacheHitInputTokens()).isZero();
        assertThat(totals.authorizedUnsentCount()).isZero();
        var extended = new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 10, 0, 10, 0, 4, 0);
        assertThat(extended.cacheHitInputTokens()).isEqualTo(4);
    }
}
