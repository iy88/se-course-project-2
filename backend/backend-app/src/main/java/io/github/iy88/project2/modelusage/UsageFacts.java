package io.github.iy88.project2.modelusage;

import io.github.iy88.project2.contracts.course.ModelUsagePort;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Consumer projection until the shared usage port carries cache and dispatch facts. */
interface UsageFacts {
    record ModelKey(String provider, String model) { }

    record Snapshot(ModelUsagePort.Summary summary, List<ModelUsagePort.DailyBucket> daily,
            Long cacheHitInputTokens, Map<ModelKey, Long> cacheByModel, Map<Instant, Long> cacheByDay) {
        static Snapshot legacy(ModelUsagePort.Summary summary, List<ModelUsagePort.DailyBucket> daily) {
            return new Snapshot(summary, daily, null, Map.of(), Map.of());
        }
    }

    record Attempt(UUID callId, String provider, String model, ModelUsagePort.Operation operation, String purpose,
            Instant startedAt, ModelUsagePort.Outcome outcome, Long latencyMs, Integer inputCount, Integer dimensions,
            Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId, String errorCode,
            UUID retryOfCallId, Long cacheHitInputTokens, Boolean sent) {
        static Attempt legacy(ModelUsagePort.Attempt attempt) {
            Boolean sent = "EMBEDDING_RECOVERY_UNKNOWN".equals(attempt.errorCode())
                    ? null : Boolean.valueOf(attempt.outcome() != ModelUsagePort.Outcome.PREPARED);
            return new Attempt(attempt.callId(), attempt.provider(), attempt.model(), attempt.operation(),
                    attempt.purpose().name(), attempt.startedAt(), attempt.outcome(), attempt.latencyMs(),
                    attempt.inputCount(), attempt.dimensions(), attempt.tokensIn(), attempt.tokensOut(),
                    attempt.totalTokens(), attempt.providerRequestId(), attempt.errorCode(), attempt.retryOfCallId(),
                    null, sent);
        }
    }

    record Page(List<Attempt> items, long total, boolean hasNext, Instant asOf) { }

    Snapshot summarize(ModelUsageQueries.Window window, boolean includeDaily);

    Page read(ModelUsageQueries.Window window, int page, int size);
}
