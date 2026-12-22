package io.github.iy88.project2.statistics.web;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.feedback.FeedbackStatistics;
import io.github.iy88.project2.feedback.stats.FeedbackMetrics;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.statistics.LearningStatistics;
import io.github.iy88.project2.statistics.LearningViews;
import io.github.iy88.project2.statistics.StatisticsOverview;
import io.github.iy88.project2.statistics.StatisticsPeriods;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** ST-05 administrator statistics: learning overview, correction metrics, and one object's reach. */
@RestController
@RequestMapping("/api/v1/admin/statistics")
@ApiAccess(value = ApiAccess.Mode.SESSION, minimum = AccessLevel.ADMIN)
public class AdminStatisticsController {
    private final StatisticsOverview overview;
    private final LearningStatistics learning;
    private final FeedbackStatistics feedback;

    public AdminStatisticsController(StatisticsOverview overview, LearningStatistics learning,
            FeedbackStatistics feedback) {
        this.overview = overview;
        this.learning = learning;
        this.feedback = feedback;
    }

    @GetMapping
    LearningOverviewView overview(@RequestParam(required = false) String period) {
        LearningViews.LearningOverview view = overview.read(period);
        return new LearningOverviewView(view.activeStudents(), view.courseVisits(), view.sectionVisits(),
                view.materialVisits(), view.newQuestionCount(), view.from(), view.to(), view.asOf(), view.daily().stream()
                        .map(bucket -> new DailyLearningView(bucket.bucketFrom(), bucket.bucketTo(),
                                bucket.activeStudents(), bucket.courseVisits(), bucket.sectionVisits(),
                                bucket.materialVisits(), bucket.newQuestionCount()))
                        .toList());
    }

    @GetMapping("/feedback")
    FeedbackStatisticsView feedback(@RequestParam(required = false) String period) {
        Duration window = StatisticsPeriods.of(period);
        Instant to = Instant.now();
        FeedbackStatistics.View view = feedback.read(to.minus(window), to);
        FeedbackMetrics.Snapshot totals = view.totals();
        return new FeedbackStatisticsView(totals.total(), totals.pending(), totals.inProgress(), totals.replied(),
                totals.avgReplySeconds(), totals.disputeCount(), totals.fallbackCount(), view.from(), view.to(),
                view.asOf(), view.daily().stream()
                        .map(bucket -> new DailyFeedbackView(bucket.bucketFrom(), bucket.bucketTo(),
                                bucket.submitted(), bucket.replied()))
                        .toList());
    }

    @GetMapping("/objects")
    ObjectStatisticsView objects(@RequestParam(required = false) String period,
            @RequestParam String objectType, @RequestParam UUID objectId) {
        Duration window = StatisticsPeriods.of(period);
        Instant to = Instant.now();
        LearningViews.ObjectStatistics view = learning.object(objectType, objectId, to.minus(window), to);
        return new ObjectStatisticsView(view.objectType(), view.objectId(), view.studentsTotal(),
                view.visitsInPeriod(), view.from(), view.to(), view.asOf(), view.daily().stream()
                        .map(bucket -> new DailyObjectView(bucket.bucketFrom(), bucket.bucketTo(), bucket.visits()))
                        .toList());
    }

    record LearningOverviewView(long activeStudents, long courseVisits, long sectionVisits, long materialVisits,
            long newQuestionCount, Instant from, Instant to, Instant asOf, List<DailyLearningView> daily) {
    }

    record DailyLearningView(Instant bucketFrom, Instant bucketTo, long activeStudents, long courseVisits,
            long sectionVisits, long materialVisits, long newQuestionCount) {
    }

    record FeedbackStatisticsView(long total, long pending, long inProgress, long replied, Long avgReplySeconds,
            long disputeCount, long fallbackCount, Instant from, Instant to, Instant asOf,
            List<DailyFeedbackView> daily) {
    }

    record DailyFeedbackView(Instant bucketFrom, Instant bucketTo, long submitted, long replied) {
    }

    record ObjectStatisticsView(String objectType, UUID objectId, long studentsTotal, long visitsInPeriod,
            Instant from, Instant to, Instant asOf, List<DailyObjectView> daily) {
    }

    record DailyObjectView(Instant bucketFrom, Instant bucketTo, long visits) {
    }
}
