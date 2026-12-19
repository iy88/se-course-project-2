package io.github.iy88.project2.modelusage;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.http.ApiAccess;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** ST-06 summary and ST-07 page of real model attempts. */
@RestController
@RequestMapping("/api/v1/admin/llm-calls")
@ApiAccess(value = ApiAccess.Mode.SESSION, minimum = AccessLevel.ADMIN)
public class ModelUsageController {
    private final ModelUsageQueries queries;

    public ModelUsageController(ModelUsageQueries queries) {
        this.queries = queries;
    }

    @GetMapping("/summary")
    SummaryView summary(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) String provider, @RequestParam(required = false) String model,
            @RequestParam(required = false) String purpose, @RequestParam(required = false) String outcome,
            @RequestParam(required = false) Boolean includeDaily) {
        ModelUsageQueries.Window window = ModelUsageQueries.Window.of(
                from, to, provider, model, purpose, outcome);
        if (Boolean.TRUE.equals(includeDaily)) {
            ModelUsagePort.SummaryWithDaily snapshot = queries.summaryWithDaily(window);
            return summaryView(snapshot.summary(), snapshot.daily());
        }
        return summaryView(queries.summary(window), null);
    }

    private static SummaryView summaryView(ModelUsagePort.Summary summary, List<ModelUsagePort.DailyBucket> daily) {
        ModelUsagePort.UsageTotals totals = summary.totals();
        List<ModelUsageView> byModel = summary.byModel().stream().map(ModelUsageView::of).toList();
        List<DailyUsageView> buckets = daily == null ? List.of() : daily.stream().map(DailyUsageView::of).toList();
        return new SummaryView(totals.preparedCount(), totals.sentCount(), totals.succeededCount(),
                totals.failedCount(), totals.unknownOutcomeCount(), totals.retryCount(), totals.tokensIn(), totals.tokensOut(), totals.totalTokens(), totals.unknownUsageCount(), byModel,
                summary.asOf(), buckets);
    }

    @GetMapping
    AttemptsView attempts(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) String provider, @RequestParam(required = false) String model,
            @RequestParam(required = false) String purpose, @RequestParam(required = false) String outcome,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        ModelUsageQueries.Attempts attempts = queries.attempts(
                ModelUsageQueries.Window.of(from, to, provider, model, purpose, outcome), page, size);
        return new AttemptsView(attempts.items().stream().map(AttemptView::of).toList(), attempts.page(),
                attempts.size(), attempts.total(), attempts.hasNext(), attempts.asOf());
    }

    record SummaryView(long prepared, long calls, long succeeded, long failed, long unknown, long retried,
            long tokensIn, long tokensOut, long totalTokens, long unknownUsage, List<ModelUsageView> byModel,
            Instant asOf, @JsonInclude(JsonInclude.Include.NON_EMPTY) List<DailyUsageView> daily) {
    }

    record DailyUsageView(Instant bucketFrom, Instant bucketTo, long prepared, long calls, long succeeded,
            long failed, long unknown, long retried, long tokensIn, long tokensOut, long totalTokens,
            long unknownUsage) {
        static DailyUsageView of(ModelUsagePort.DailyBucket bucket) {
            ModelUsagePort.UsageTotals usage = bucket.totals();
            return new DailyUsageView(bucket.bucketFrom(), bucket.bucketTo(), usage.preparedCount(),
                    usage.sentCount(), usage.succeededCount(), usage.failedCount(), usage.unknownOutcomeCount(),
                    usage.retryCount(), usage.tokensIn(), usage.tokensOut(), usage.totalTokens(),
                    usage.unknownUsageCount());
        }
    }

    record ModelUsageView(String provider, String model, long prepared, long calls, long succeeded, long failed,
            long unknown, long retried, long tokensIn, long tokensOut, long totalTokens, long unknownUsage) {
        static ModelUsageView of(ModelUsagePort.ModelTotals totals) {
            ModelUsagePort.UsageTotals usage = totals.totals();
            return new ModelUsageView(totals.provider(), totals.model(), usage.preparedCount(), usage.sentCount(),
                    usage.succeededCount(), usage.failedCount(), usage.unknownOutcomeCount(), usage.retryCount(),
                    usage.tokensIn(), usage.tokensOut(), usage.totalTokens(), usage.unknownUsageCount());
        }
    }

    record AttemptsView(List<AttemptView> items, int page, int size, long total, boolean hasNext, Instant asOf) {
    }

    record AttemptView(UUID callId, String provider, String model, String operation, String purpose,
            Instant startedAt, String outcome, Long latencyMs, Integer inputCount, Integer dimensions,
            Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId, String errorCode,
            UUID retryOfCallId) {
        static AttemptView of(ModelUsagePort.Attempt attempt) {
            return new AttemptView(attempt.callId(), attempt.provider(), attempt.model(), attempt.operation().name(),
                    attempt.purpose().name(), attempt.startedAt(), attempt.outcome().name(), attempt.latencyMs(),
                    attempt.inputCount(), attempt.dimensions(), attempt.tokensIn(), attempt.tokensOut(),
                    attempt.totalTokens(), attempt.providerRequestId(), attempt.errorCode(), attempt.retryOfCallId());
        }
    }
}
