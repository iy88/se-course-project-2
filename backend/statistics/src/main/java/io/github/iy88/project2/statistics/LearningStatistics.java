package io.github.iy88.project2.statistics;

import java.time.Instant;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Aggregates the learning side of the administrator statistics view. */
@Service
public class LearningStatistics {
    private final LearningRepository repository;

    public LearningStatistics(LearningRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public LearningViews.LearningAggregates read(String objectType, UUID objectId, Instant from, Instant to) {
        Instant asOf = Instant.now();
        LearningViews.ObjectAggregate object = objectType == null ? null : object(objectType, objectId, from, to);
        return new LearningViews.LearningAggregates(asOf, object, repository.activeStudents(from, to),
                repository.courseVisitsInPeriod(from, to), repository.sectionVisitsInPeriod(from, to),
                repository.materialVisitsInPeriod(from, to));
    }

    private LearningViews.ObjectAggregate object(String objectType, UUID objectId, Instant from, Instant to) {
        return switch (objectType) {
            case "course" -> new LearningViews.ObjectAggregate(objectType, objectId,
                    repository.courseStudentCount(objectId), repository.courseVisits(objectId, from, to));
            case "section" -> new LearningViews.ObjectAggregate(objectType, objectId,
                    repository.sectionStudentCount(objectId), repository.sectionVisits(objectId, from, to));
            case "material" -> new LearningViews.ObjectAggregate(objectType, objectId,
                    repository.materialStudentCount(objectId), repository.materialVisits(objectId, from, to));
            default -> throw new LearningFailure(400, "INVALID_REQUEST", "Unknown statistics object type.");
        };
    }
}
