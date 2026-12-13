package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Records the explicit access confirmation a client sends after a section body is rendered.
 * Reads of the course, table of contents, or section never produce a confirmation.
 */
@Service
public class LearningVisits {
    private final LearningRepository repository;
    private final ObjectProvider<CoursePorts> courses;

    public LearningVisits(LearningRepository repository, ObjectProvider<CoursePorts> courses) {
        this.repository = repository;
        this.courses = courses;
    }

    @Transactional
    public void confirm(UUID accountId, AccessLevel accessLevel, LearningViews.VisitRequest request) {
        LearningPorts.ActorRole role = roleOf(accessLevel);
        var existing = repository.findVisit(accountId, request.visitId());
        if (existing.isPresent()) {
            replay(existing.get(), request);
            return;
        }
        requirePublishedVersion(request.courseId(), request.contentId());
        var visit = new LearningVisitEntity(UUID.randomUUID(), accountId, request.courseId(), request.contentId(),
                request.sectionId(), request.visitId(), role, role == LearningPorts.ActorRole.STUDENT, Instant.now());
        try {
            repository.insertVisit(visit);
        } catch (DataIntegrityViolationException concurrent) {
            // The same visit confirmed twice at once keeps one row and the stored payload decides.
            replay(repository.findVisit(accountId, request.visitId()).orElseThrow(() -> concurrent), request);
        }
    }

    private static void replay(LearningVisitEntity stored, LearningViews.VisitRequest request) {
        if (!stored.matches(request.courseId(), request.contentId(), request.sectionId())) {
            throw new LearningFailure(409, "LEARNING_VISIT_CONFLICT",
                    "This visit was already confirmed for another target.");
        }
    }

    private void requirePublishedVersion(UUID courseId, UUID contentId) {
        CoursePorts ports = courses.getIfAvailable();
        if (ports == null) {
            throw new LearningFailure(503, "LEARNING_UNAVAILABLE", "Learning records are temporarily unavailable.");
        }
        var active = ports.activeProjection(List.of(courseId), List.of()).courses().stream()
                .filter(course -> Objects.equals(course.courseId(), courseId)).findFirst();
        if (active.isEmpty()) {
            throw new LearningFailure(404, "COURSE_NOT_FOUND", "Course not found.");
        }
        if (!Objects.equals(active.get().contentId(), contentId)) {
            throw new LearningFailure(409, "COURSE_CONTENT_CHANGED", "This course changed. Reload the section.");
        }
    }

    static LearningPorts.ActorRole roleOf(AccessLevel accessLevel) {
        return switch (accessLevel) {
            case TEACHER -> LearningPorts.ActorRole.TEACHER;
            case ADMIN -> LearningPorts.ActorRole.ADMIN;
            // Pending teachers hold student access until their application is approved.
            case STUDENT, PENDING_TEACHER -> LearningPorts.ActorRole.STUDENT;
        };
    }
}
