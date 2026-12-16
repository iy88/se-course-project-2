package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.LearningPorts;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Authoritative participant counts. Consumers embed these numbers; they never derive a count from
 * personal records.
 */
@Service
public class CourseStudentCounts implements LearningPorts.CourseCounts {
    private final LearningRepository repository;
    private final ObjectProvider<CoursePorts> courses;

    public CourseStudentCounts(LearningRepository repository, ObjectProvider<CoursePorts> courses) {
        this.repository = repository;
        this.courses = courses;
    }

    @Override
    @Transactional(readOnly = true)
    public LearningPorts.Counts getCourseCounts(List<UUID> courseIds) {
        Map<UUID, Long> counts = repository.courseStudentCounts(new HashSet<>(courseIds));
        List<LearningPorts.Count> items = courseIds.stream().distinct()
                .map(courseId -> new LearningPorts.Count(courseId, counts.getOrDefault(courseId, 0L))).toList();
        return new LearningPorts.Counts(Instant.now(), items);
    }

    /** ST-02. The requested course must still be published. */
    @Transactional(readOnly = true)
    public LearningViews.CourseCounts courseCount(UUID courseId) {
        CoursePorts ports = courses.getIfAvailable();
        if (ports == null) {
            throw new LearningFailure(503, "STATISTICS_UNAVAILABLE", "Statistics are temporarily unavailable.");
        }
        boolean published = ports.activeProjection(List.of(courseId), List.of()).courses().stream()
                .anyMatch(course -> Objects.equals(course.courseId(), courseId));
        if (!published) {
            throw new LearningFailure(404, "COURSE_NOT_FOUND", "Course not found.");
        }
        return new LearningViews.CourseCounts(Instant.now(),
                List.of(new LearningViews.CourseStudentCount(courseId, repository.courseStudentCount(courseId))));
    }

    /** ST-03. Section visibility is resolved by the course slice; only confirmed visits are counted. */
    @Transactional(readOnly = true)
    public LearningViews.SectionStudentCounts sectionCounts(List<UUID> sectionIds) {
        Map<UUID, Long> counts = repository.sectionStudentCounts(new HashSet<>(sectionIds));
        List<LearningViews.SectionCount> items = sectionIds.stream().distinct()
                .map(sectionId -> new LearningViews.SectionCount(sectionId, counts.getOrDefault(sectionId, 0L)))
                .toList();
        return new LearningViews.SectionStudentCounts(Instant.now(), items);
    }
}
