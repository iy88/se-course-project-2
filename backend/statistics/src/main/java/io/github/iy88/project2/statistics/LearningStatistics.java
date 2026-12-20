package io.github.iy88.project2.statistics;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Aggregates the learning side of the administrator statistics pages by Asia/Shanghai day. */
@Service
public class LearningStatistics {
    private final LearningRepository repository;

    public LearningStatistics(LearningRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public LearningViews.LearningOverview overview(Instant from, Instant to) {
        List<Object[]> rows = repository.learningTotals(from, to);
        Object[] totals = rows.getFirst();
        List<LearningViews.DailyLearning> daily = rows.stream().skip(1).map(row -> {
            DayBuckets.Window window = DayBuckets.clip(DayBuckets.dateOf(row[0]), from, to);
            return new LearningViews.DailyLearning(window.from(), window.to(), count(row, 1), count(row, 2),
                    count(row, 3), count(row, 4), count(row, 5));
        }).toList();
        return new LearningViews.LearningOverview(count(totals, 1), count(totals, 2), count(totals, 3),
                count(totals, 4), count(totals, 5), from, to, Instant.now(), daily);
    }

    private static long count(Object[] row, int index) {
        return ((Number) row[index]).longValue();
    }

    @Transactional(readOnly = true)
    public LearningViews.ObjectStatistics object(String objectType, UUID objectId, Instant from, Instant to) {
        List<Object[]> rows = switch (objectType) {
            case "course" -> repository.dailyCourseVisits(objectId, from, to);
            case "section" -> repository.dailySectionVisits(objectId, from, to);
            case "material" -> repository.dailyMaterialVisitsOf(objectId, from, to);
            default -> throw new LearningFailure(400, "INVALID_REQUEST", "Unknown statistics object type.");
        };
        Map<LocalDate, Long> visits = dailyVisits(rows);
        List<LearningViews.DailyObjectVisits> daily = visits.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> {
                    DayBuckets.Window window = DayBuckets.clip(entry.getKey(), from, to);
                    return new LearningViews.DailyObjectVisits(window.from(), window.to(), entry.getValue());
                })
                .toList();
        long students = switch (objectType) {
            case "course" -> repository.courseStudentCount(objectId);
            case "section" -> repository.sectionStudentCount(objectId);
            default -> repository.materialStudentCount(objectId);
        };
        long total = switch (objectType) {
            case "course" -> repository.courseVisits(objectId, from, to);
            case "section" -> repository.sectionVisits(objectId, from, to);
            default -> repository.materialVisits(objectId, from, to);
        };
        return new LearningViews.ObjectStatistics(objectType, objectId, students, total, from, to, Instant.now(), daily);
    }

    private static Map<LocalDate, Long> dailyVisits(List<Object[]> rows) {
        Map<LocalDate, Long> days = new HashMap<>();
        for (Object[] row : rows) {
            days.put(DayBuckets.dateOf(row[0]), ((Number) row[1]).longValue());
        }
        return days;
    }
}
