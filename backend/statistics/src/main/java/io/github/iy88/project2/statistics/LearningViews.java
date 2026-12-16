package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.course.LearningPorts;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Wire-level views for the learning access confirmation, participant counts, and statistics. */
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

    public record DailyLearning(Instant bucketFrom, Instant bucketTo, long activeStudents, long courseVisits,
            long sectionVisits, long materialVisits) {
    }

    public record DailyObjectVisits(Instant bucketFrom, Instant bucketTo, long visits) {
    }

    /** Overview totals with Asia/Shanghai daily buckets for fact days; each bucket intersects the requested window. */
    public record LearningOverview(long activeStudents, long courseVisits, long sectionVisits, long materialVisits,
            Instant from, Instant to, Instant asOf, List<DailyLearning> daily) {
    }

    public record ObjectStatistics(String objectType, UUID objectId, long studentsTotal, long visitsInPeriod,
            Instant from, Instant to, Instant asOf, List<DailyObjectVisits> daily) {
    }

    /** Snapshot of one learning aggregate. */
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

    /** ST-01 personal records assembled from access facts and provider-supplied current titles. */
    public record PersonalRecords(List<PersonalCourse> courses, List<PersonalMaterial> uncategorizedMaterials,
            List<Object> uncategorizedQuestions) {
    }

    public record PersonalCourse(UUID courseId, String title, Instant visitedAt, List<PersonalSection> sections,
            List<PersonalMaterialVisit> materials, List<Object> questions) {
    }

    public record PersonalSection(UUID sectionId, String title, Instant visitedAt) {
    }

    public record PersonalMaterialVisit(UUID materialId, String title, UUID sectionId, Instant visitedAt) {
    }

    public record PersonalMaterial(UUID materialId, String title, Instant visitedAt, String source) {
    }
}
