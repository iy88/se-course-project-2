package io.github.iy88.project2.contracts.course;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface ModelUsagePort {
    enum Purpose {
        SEARCH_QUERY, COURSE_INDEX, MATERIAL_INDEX,
        QA_PLAN, QA_QUERY, QA_RERANK, QA_GENERATION, QA_TITLE
    }

    enum Operation { EMBEDDING, GENERATION, RERANK }

    enum Outcome { PREPARED, SUCCEEDED, FAILED, UNKNOWN }

    /** Deep pages are rejected instead of scanning earlier records. */
    long MAX_PAGE_OFFSET = 10_000;

    /** Maximum filter span accepted for daily buckets; summary and detail reads are not bounded by it. */
    Duration MAX_DAILY_WINDOW = Duration.ofDays(31);

    /**
     * Exact-match filter over the half-open window {@code [from, to)}. Model-only filters keep
     * exact model ID semantics across every provider; provider and model together select one pair.
     */
    record Filter(Instant from, Instant to, String provider, String model, Purpose purpose, Outcome outcome) { }

    record Attempt(UUID callId, String provider, String model, Operation operation, Purpose purpose,
            Instant startedAt, Outcome outcome, Long latencyMs, Integer inputCount, Integer dimensions,
            Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId, String errorCode,
            UUID retryOfCallId, Long cacheHitInputTokens, Instant sentAt, Instant endedAt) {

        /** A request is sent only after outbound authorization has been confirmed and dispatched once. */
        public boolean sent() {
            return sentAt != null;
        }
    }

    record AttemptPage(List<Attempt> items, long total, boolean hasNext, Instant asOf) { }

    // No applicable sends yield zero. Otherwise sum only reported values, or null if absent.
    // unknownUsageCount counts terminal sent
    // attempts missing any applicable field once. PREPARED attempts never contribute usage.
    // authorizedUnsentCount counts attempts that passed authorization but never confirmed dispatch;
    // those attempts are excluded from sentCount and keep provider delivery unknown.
    record UsageTotals(long preparedCount, long sentCount, long succeededCount, long failedCount, long unknownOutcomeCount,
            long retryCount, Long tokensIn, Long tokensOut, Long totalTokens, long unknownUsageCount,
            Long cacheHitInputTokens, long authorizedUnsentCount) { }

    record ModelTotals(String provider, String model, UsageTotals totals) { }

    record Summary(Instant asOf, UsageTotals totals, List<ModelTotals> byModel) { }

    // Daily buckets cover only Asia/Shanghai calendar days with matching facts; bounds are clipped to the filter.
    record DailyBucket(Instant bucketFrom, Instant bucketTo, UsageTotals totals) { }

    record SummaryWithDaily(Summary summary, List<DailyBucket> daily) { }

    interface DailyAnalytics {
        // Returns summary and Asia/Shanghai daily buckets from the same filtered fact population.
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
