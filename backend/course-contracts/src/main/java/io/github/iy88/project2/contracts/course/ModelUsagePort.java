package io.github.iy88.project2.contracts.course;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface ModelUsagePort {
    enum Purpose { SEARCH_QUERY, COURSE_INDEX, MATERIAL_INDEX }

    enum Operation { EMBEDDING, GENERATION, RERANK }

    enum Outcome { PREPARED, SUCCEEDED, FAILED, UNKNOWN }

    /** Deep pages are rejected instead of scanning earlier records. */
    long MAX_PAGE_OFFSET = 10_000;

    record Filter(Instant from, Instant to, String model, Purpose purpose, Outcome outcome) { }

    record Attempt(UUID callId, String provider, String model, Operation operation, Purpose purpose,
            Instant startedAt, Outcome outcome, Long latencyMs, Integer inputCount, Integer dimensions,
            Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId, String errorCode,
            UUID retryOfCallId) { }

    record AttemptPage(List<Attempt> items, long total, boolean hasNext, Instant asOf) { }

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
     * Reads one page in descending {@code (startedAt, callId)} order. Page numbers start at 1 and
     * callers apply the shared page-size limit. Offsets above {@link #MAX_PAGE_OFFSET} are
     * invalid, and {@code hasNext} is false when the next page would exceed that bound.
     */
    AttemptPage read(Filter filter, int page, int size);

    // Aggregates all matching sent attempts from one consistent read, not a page of details.
    Summary summarize(Filter filter);
}
