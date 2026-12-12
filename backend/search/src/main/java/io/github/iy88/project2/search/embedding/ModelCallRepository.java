package io.github.iy88.project2.search.embedding;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface ModelCallRepository {
    void prepare(ModelCall call);

    void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
            Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
            String errorCode);

    void notSent(UUID callId, Long latencyMs, String errorCode);

    List<ModelCall> find(ModelUsagePort.Filter filter, Position cursor, int limit);

    List<ModelCall> all(ModelUsagePort.Filter filter);

    long count(ModelUsagePort.Filter filter);

    Instant asOf();

    record Position(Instant startedAt, UUID callId) { }
}
