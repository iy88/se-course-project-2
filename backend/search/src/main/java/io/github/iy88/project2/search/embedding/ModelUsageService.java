package io.github.iy88.project2.search.embedding;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

public class ModelUsageService implements ModelUsagePort, ModelUsagePort.DailyAnalytics {
    private final ModelCallRepository repository;

    public ModelUsageService(ModelCallRepository repository) {
        this.repository = Objects.requireNonNull(repository);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AttemptPage read(Filter filter, int page, int size) {
        if (page < 1 || size < 1) {
            throw new IllegalArgumentException("Usage page and size must be positive");
        }
        long offset = (page - 1L) * size;
        if (offset > ModelUsagePort.MAX_PAGE_OFFSET) {
            throw new IllegalArgumentException("Usage page offset exceeds the bound");
        }
        List<ModelCall> rows = repository.find(filter, Math.toIntExact(offset), size);
        long total = repository.count(filter);
        long nextOffset = offset + size;
        boolean hasNext = nextOffset < total && nextOffset <= ModelUsagePort.MAX_PAGE_OFFSET;
        return new AttemptPage(rows.stream().map(ModelUsageService::attempt).toList(), total, hasNext,
                repository.asOf());
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Summary summarize(Filter filter) {
        return summary(repository.asOf(), filter);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SummaryWithDaily summarizeWithDaily(Filter filter) {
        if (Duration.between(filter.from(), filter.to()).compareTo(ModelUsagePort.MAX_DAILY_WINDOW) > 0) {
            throw new IllegalArgumentException("Daily usage window exceeds the bound");
        }
        return new SummaryWithDaily(summary(repository.asOf(), filter), repository.daily(filter));
    }

    private Summary summary(Instant asOf, Filter filter) {
        return new Summary(asOf, repository.totals(filter), repository.byModel(filter));
    }

    private static Attempt attempt(ModelCall call) {
        // Recovery could not establish dispatch; the legacy aggregate excludes these calls as well.
        if ("EMBEDDING_RECOVERY_UNKNOWN".equals(call.errorCode())) {
            return new Attempt(call.callId(), call.provider(), call.model(), call.operation(), call.purpose(),
                    call.startedAt(), call.outcome(), call.latencyMs(), call.inputCount(), call.dimensions(),
                    call.tokensIn(), call.tokensOut(), call.totalTokens(), call.providerRequestId(), call.errorCode(),
                    call.retryOfCallId(), null, null, null);
        }
        return new Attempt(call.callId(), call.provider(), call.model(), call.operation(), call.purpose(),
                call.startedAt(), call.outcome(), call.latencyMs(), call.inputCount(), call.dimensions(),
                call.tokensIn(), call.tokensOut(), call.totalTokens(), call.providerRequestId(), call.errorCode(),
                call.retryOfCallId());
    }
}
