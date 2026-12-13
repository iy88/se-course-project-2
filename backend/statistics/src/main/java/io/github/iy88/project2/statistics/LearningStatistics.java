package io.github.iy88.project2.statistics;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Aggregates the learning side of the administrator statistics pages. */
@Service
public class LearningStatistics {
    private final LearningRepository repository;

    public LearningStatistics(LearningRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public LearningViews.LearningOverview overview(Instant from, Instant to) {
        Map<LocalDate, long[]> days = new HashMap<>();
        for (Object[] row : repository.dailyLearning(from, to)) {
            days.computeIfAbsent(dateOf(row[0]), key -> new long[3]);
            long[] counts = days.get(dateOf(row[0]));
            counts[0] = ((Number) row[1]).longValue();
            counts[1] = ((Number) row[2]).longValue();
            counts[2] = ((Number) row[3]).longValue();
        }
        Map<LocalDate, Long> materials = materialDays(repository.dailyMaterialVisits(from, to));
        List<LearningViews.DailyLearning> daily = DayBuckets.between(from, to).stream()
                .map(window -> {
                    long[] counts = days.getOrDefault(dateOf(window.from()), new long[3]);
                    return new LearningViews.DailyLearning(window.from(), window.to(), counts[0], counts[1], counts[2],
                            materials.getOrDefault(dateOf(window.from()), 0L));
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
        Map<LocalDate, Long> visits = materialDays(rows);
        List<LearningViews.DailyObjectVisits> daily = DayBuckets.between(from, to).stream()
                .map(window -> new LearningViews.DailyObjectVisits(window.from(), window.to(),
                        visits.getOrDefault(dateOf(window.from()), 0L)))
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

    private static Map<LocalDate, Long> materialDays(List<Object[]> rows) {
        Map<LocalDate, Long> days = new HashMap<>();
        for (Object[] row : rows) {
            days.put(dateOf(row[0]), ((Number) row[1]).longValue());
        }
        return days;
    }

    private static LocalDate dateOf(Object value) {
        if (value instanceof LocalDate date) {
            return date;
        }
        if (value instanceof Instant instant) {
            return instant.atZone(ZoneOffset.UTC).toLocalDate();
        }
        if (value instanceof java.sql.Date date) {
            return date.toLocalDate();
        }
        return ((java.sql.Timestamp) value).toInstant().atZone(ZoneOffset.UTC).toLocalDate();
    }
}
