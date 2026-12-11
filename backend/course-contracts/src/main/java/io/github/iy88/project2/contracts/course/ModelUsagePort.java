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

    record AttemptPage(List<Attempt> items, long total, String nextCursor, Instant asOf) { }

    AttemptPage read(Filter filter, String cursor, int limit);
}
