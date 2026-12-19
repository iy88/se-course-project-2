package io.github.iy88.project2.search.embedding;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ModelCallRepository {
    void prepare(ModelCall call);

    void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
            Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
            String errorCode);

    void notSent(UUID callId, Long latencyMs, String errorCode);

    List<ModelCall> find(ModelUsagePort.Filter filter, int offset, int limit);

    long count(ModelUsagePort.Filter filter);

    ModelUsagePort.UsageTotals totals(ModelUsagePort.Filter filter);

    List<ModelUsagePort.ModelTotals> byModel(ModelUsagePort.Filter filter);

    List<ModelUsagePort.DailyBucket> daily(ModelUsagePort.Filter filter);

    Instant asOf();

    /** The latest call of an identified request that was sent; an unsent or unconfirmed one is not sent. */
    Optional<ModelCall> lastSentCall(String requestKey);
}
