package io.github.iy88.project2.statistics;

import java.time.Duration;
import java.time.Instant;

import org.springframework.stereotype.Service;

/** Platform learning totals with Asia/Shanghai daily activity for the statistics overview and learning page. */
@Service
public class StatisticsOverview {
    private final LearningStatistics learning;

    public StatisticsOverview(LearningStatistics learning) {
        this.learning = learning;
    }

    public LearningViews.LearningOverview read(String period) {
        Duration window = StatisticsPeriods.of(period);
        Instant to = Instant.now();
        return learning.overview(to.minus(window), to);
    }
}
