package io.github.iy88.project2.statistics;

import java.time.Duration;

/** Shared interpretation of the 7-day and 30-day statistics periods. */
public final class StatisticsPeriods {
    private StatisticsPeriods() {
    }

    public static Duration of(String raw) {
        if (raw == null || raw.equals("7d")) {
            return Duration.ofDays(7);
        }
        if (raw.equals("30d")) {
            return Duration.ofDays(30);
        }
        throw new LearningFailure(400, "INVALID_REQUEST", "Invalid period.");
    }
}
