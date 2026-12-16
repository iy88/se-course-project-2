package io.github.iy88.project2.contracts.course;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface ModelUsagePort {
    enum Purpose { SEARCH_QUERY, COURSE_INDEX, MATERIAL_INDEX }

    enum Operation { EMBEDDING, GENERATION, RERANK }

    enum Outcome { PREPARED, SUCCEEDED, FAILED, UNKNOWN }

    record Filter(Instant from, Instant to, String model, Purpose purpose, Outcome outcome) { }

    record Attempt(UUID callId, String provider, String model, Operation operation, Purpose purpose,
            Instant startedAt, Outcome outcome, Long latencyMs, Integer inputCount, Integer dimensions,
            Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId, String errorCode,
            UUID retryOfCallId) { }

    record AttemptPage(List<Attempt> items, long total, Instant asOf) { }

    record UsageTotals(long preparedCount, long sentCount, long succeededCount, long failedCount, long unknownOutcomeCount,
            long retryCount, Long knownTokensIn, Long knownTokensOut, Long knownTotalTokens,
            long unknownUsageCount) { }

    record ModelTotals(String provider, String model, UsageTotals totals) { }

    record Summary(Instant asOf, UsageTotals totals, List<ModelTotals> byModel) { }

    record DailyBucket(Instant bucketFrom, Instant bucketTo, UsageTotals totals) { }

    record SummaryWithDaily(Summary summary, List<DailyBucket> daily) { }

    interface DailyAnalytics {
        // Returns summary and UTC daily buckets from the same filtered fact population.
        SummaryWithDaily summarizeWithDaily(Filter filter);
    }

    /**
     * Reads one bounded slice of matching attempts using the provider's persistence paging
     * directly. Results are ordered by {@code startedAt DESC, callId DESC}; filters use the
     * half-open window and exact model, purpose and outcome matches. {@code offset} is zero-based
     * and may be large; an offset beyond the matching set returns an empty list together with
     * {@code total} and {@code asOf}. Implementations return at most {@code limit} rows without
     * loading preceding pages.
     */
    AttemptPage read(Filter filter, long offset, int limit);

    // Aggregates all matching sent attempts from one consistent read, not a page of details.
    Summary summarize(Filter filter);
}
