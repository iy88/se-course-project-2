package io.github.iy88.project2.statistics.web;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.feedback.stats.FeedbackMetrics;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.statistics.LearningViews;
import io.github.iy88.project2.statistics.StatisticsOverview;

import java.time.Instant;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** ST-05 administrator statistics. Reads one consistent snapshot of every aggregate section. */
@RestController
@RequestMapping("/api/v1/admin/statistics")
@ApiAccess(value = ApiAccess.Mode.SESSION, minimum = AccessLevel.ADMIN)
public class AdminStatisticsController {
    private final StatisticsOverview statistics;

    public AdminStatisticsController(StatisticsOverview statistics) {
        this.statistics = statistics;
    }

    @GetMapping
    AdminStatisticsView read(@RequestParam(required = false) String period,
            @RequestParam(required = false) String objectType, @RequestParam(required = false) UUID objectId) {
        StatisticsOverview.View view = statistics.read(period, objectType, objectId);
        return new AdminStatisticsView(object(view.learning().object()), feedback(view.feedback()),
                new LearningMetrics(view.learning().activeStudents(), view.learning().courseVisits(),
                        view.learning().sectionVisits(), view.learning().materialVisits(), 0),
                llm(view.llm()), view.asOf());
    }

    private static ObjectMetrics object(LearningViews.ObjectAggregate object) {
        return object == null ? null : new ObjectMetrics(object.objectType(), object.objectId(),
                object.studentsTotal(), object.visitsInPeriod());
    }

    private static FeedbackMetricsView feedback(FeedbackMetrics.Snapshot snapshot) {
        return new FeedbackMetricsView(snapshot.total(), snapshot.pending(), snapshot.inProgress(), snapshot.replied(),
                snapshot.avgReplySeconds(), snapshot.disputeCount(), snapshot.fallbackCount());
    }

    private static LlmMetrics llm(ModelUsagePort.Summary summary) {
        ModelUsagePort.UsageTotals totals = summary.totals();
        return new LlmMetrics(totals.preparedCount(), totals.sentCount(), totals.succeededCount(), totals.failedCount(),
                totals.unknownOutcomeCount(), totals.retryCount(), totals.knownTokensIn(), totals.knownTokensOut(),
                totals.knownTotalTokens(), totals.unknownUsageCount());
    }

    record AdminStatisticsView(ObjectMetrics object, FeedbackMetricsView feedback, LearningMetrics learning,
            LlmMetrics llm, Instant asOf) {
    }

    record ObjectMetrics(String objectType, UUID objectId, long studentsTotal, long visitsInPeriod) {
    }

    record FeedbackMetricsView(long total, long pending, long inProgress, long replied, Long avgReplySeconds,
            long disputeCount, long fallbackCount) {
    }

    record LearningMetrics(long activeStudents, long courseVisits, long sectionVisits, long materialVisits,
            int questions) {
    }

    record LlmMetrics(long prepared, long calls, long succeeded, long failed, long unknown, long retried,
            Long tokensIn, Long tokensOut, Long totalTokens, long unknownUsage) {
    }
}
