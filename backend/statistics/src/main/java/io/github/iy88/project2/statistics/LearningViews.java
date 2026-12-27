package io.github.iy88.project2.statistics;


import java.time.Instant;
import java.time.LocalDate;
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

    public record StudentVisitCount(long studentVisits, Instant asOf) {
    }

    public record DailyLearning(Instant bucketFrom, Instant bucketTo, long activeStudents, long courseVisits,
            long sectionVisits, long materialVisits, long questionCount) {
    }

    public record DailyObjectVisits(Instant bucketFrom, Instant bucketTo, long visits) {
    }

    /** Overview totals with Asia/Shanghai daily buckets for fact days; each bucket intersects the requested window. */
    public record LearningOverview(long activeStudents, long courseVisits, long sectionVisits, long materialVisits,
            long questionCount, Instant from, Instant to, Instant asOf, List<DailyLearning> daily) {
    }

    public record ObjectStatistics(String objectType, UUID objectId, long studentsTotal, long visitsInPeriod,
            Instant from, Instant to, Instant asOf, List<DailyObjectVisits> daily) {
    }

    public record RecentCourses(List<RecentCourse> items) {
    }

    public record RecentCourse(UUID courseId, String title, String cover, Instant visitedAt,
            RecentResumeSection resumeSection, List<UUID> visitedSectionIds, RecentPractice practice) {
    }

    public record RecentPractice(UUID attemptId, UUID sectionId, String title, Instant submittedAt) {
    }

    public record RecentResumeSection(UUID sectionId, String title, Instant visitedAt) {
    }

    public record RecentBrowsing(Instant asOf, List<BrowseDay> items, String nextCursor) {
    }

    public record BrowseDay(LocalDate date, BrowsePeriod period, List<BrowseCourseItem> items) {
    }

    public enum BrowsePeriod { TODAY, YESTERDAY, LAST_WEEK }

    public record BrowseCourseItem(String itemType, UUID courseId, String title, String cover,
            Instant visitedAt, BrowseSectionVisit section, BrowseMaterialVisit material, RecentPractice practice) {
        public BrowseCourseItem(UUID courseId, String title, String cover, Instant visitedAt,
                BrowseSectionVisit section, BrowseMaterialVisit material, RecentPractice practice) {
            this("COURSE", courseId, title, cover, visitedAt, section, material, practice);
        }
    }

    public record BrowseSectionVisit(UUID sectionId, String title, Instant visitedAt) {
    }

    public record BrowseMaterialVisit(UUID materialId, String title, Instant visitedAt) {
    }
}
