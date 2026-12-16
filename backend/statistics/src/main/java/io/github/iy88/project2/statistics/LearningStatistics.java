package io.github.iy88.project2.statistics;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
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
        Map<LocalDate, long[]> learningDays = new HashMap<>();
        for (Object[] row : repository.dailyLearning(from, to)) {
            LocalDate day = DayBuckets.dateOf(row[0]);
            long[] counts = learningDays.computeIfAbsent(day, ignored -> new long[3]);
            counts[0] = ((Number) row[1]).longValue();
            counts[1] = ((Number) row[2]).longValue();
            counts[2] = ((Number) row[3]).longValue();
        }
        Map<LocalDate, Long> materialDays = dailyVisits(repository.dailyMaterialVisits(from, to));
        var factDays = new TreeSet<LocalDate>();
        factDays.addAll(learningDays.keySet());
        factDays.addAll(materialDays.keySet());
        List<LearningViews.DailyLearning> daily = factDays.stream().map(day -> {
            DayBuckets.Window window = DayBuckets.clip(day, from, to);
            long[] counts = learningDays.get(day);
            return new LearningViews.DailyLearning(window.from(), window.to(),
                    counts == null ? 0L : counts[0], counts == null ? 0L : counts[1],
                    counts == null ? 0L : counts[2], materialDays.getOrDefault(day, 0L));
        }).toList();
        return new LearningViews.LearningOverview(repository.activeStudents(from, to),
                repository.courseVisitsInPeriod(from, to), repository.sectionVisitsInPeriod(from, to),
                repository.materialVisitsInPeriod(from, to), from, to, Instant.now(), daily);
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
