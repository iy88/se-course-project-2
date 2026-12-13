package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.course.LearningPorts;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Wire-level views for the learning access confirmation and participant count reads. */
public final class LearningViews {
    private LearningViews() {
    }

    public record VisitRequest(UUID visitId, UUID courseId, UUID contentId, UUID sectionId) {
    }

    public record CourseStudentCount(UUID courseId, long studentCount) {
    }

    public record CourseCounts(Instant asOf, List<CourseStudentCount> items) {
    }

    public record SectionCount(UUID sectionId, long studentCount) {
    }

    public record SectionStudentCounts(Instant asOf, List<SectionCount> items) {
    }

    /**
     * Snapshot of one learning aggregate. The object dimension is null when the caller did not ask
     * for a single object.
     */
    public record LearningAggregates(Instant asOf, ObjectAggregate object, long activeStudents,
            long courseVisits, long sectionVisits, long materialVisits) {
    }

    public record ObjectAggregate(String objectType, UUID objectId, long studentsTotal, long visitsInPeriod) {
    }

    public record VisitKey(UUID accountId, UUID visitId) {
    }

    public record VisitRecord(UUID eventId, UUID accountId, UUID courseId, UUID contentId, UUID sectionId,
            UUID visitId, LearningPorts.ActorRole actorRole, boolean countsAsStudent, Instant occurredAt) {
    }
}
