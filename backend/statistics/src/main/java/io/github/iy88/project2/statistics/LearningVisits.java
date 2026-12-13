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
    private final LearningVisitStore store;
    private final ObjectProvider<CoursePorts> courses;
    private final ObjectProvider<LearningPorts.CourseRecordTitles> titles;

    public LearningVisits(LearningVisitStore store, ObjectProvider<CoursePorts> courses,
            ObjectProvider<LearningPorts.CourseRecordTitles> titles) {
        this.store = store;
        this.courses = courses;
        this.titles = titles;
    }

    /**
     * Not transactional on purpose: a concurrent duplicate aborts the inserting transaction, so the
     * recovery read must open its own transaction.
     */
    public void confirm(UUID accountId, AccessLevel accessLevel, LearningViews.VisitRequest request) {
        LearningPorts.ActorRole role = roleOf(accessLevel);
        var existing = store.find(accountId, request.visitId());
        if (existing.isPresent()) {
            replay(existing.get(), request);
            return;
        }
        requirePublishedVersion(accountId, request);
        var visit = new LearningVisitEntity(UUID.randomUUID(), accountId, request.courseId(), request.contentId(),
                request.sectionId(), request.visitId(), role, role == LearningPorts.ActorRole.STUDENT, Instant.now());
        try {
            store.insert(visit);
        } catch (DataIntegrityViolationException concurrent) {
            // The same visit confirmed twice at once keeps one row and the stored payload decides.
            replay(store.find(accountId, request.visitId()).orElseThrow(() -> concurrent), request);
        }
    }

    private static void replay(LearningVisitEntity stored, LearningViews.VisitRequest request) {
        if (!stored.matches(request.courseId(), request.contentId(), request.sectionId())) {
            throw new LearningFailure(409, "LEARNING_VISIT_CONFLICT",
                    "This visit was already confirmed for another target.");
        }
    }

    private void requirePublishedVersion(UUID accountId, LearningViews.VisitRequest request) {
        CoursePorts ports = courses.getIfAvailable();
        if (ports == null) {
            throw new LearningFailure(503, "LEARNING_UNAVAILABLE", "Learning records are temporarily unavailable.");
        }
        var active = ports.activeProjection(List.of(request.courseId()), List.of()).courses().stream()
                .filter(course -> Objects.equals(course.courseId(), request.courseId())).findFirst();
        if (active.isEmpty()) {
            throw new LearningFailure(404, "COURSE_NOT_FOUND", "Course not found.");
        }
        if (!Objects.equals(active.get().contentId(), request.contentId())) {
            throw new LearningFailure(409, "COURSE_CONTENT_CHANGED", "This course changed. Reload the section.");
        }
        requireVisibleSection(accountId, request);
    }

    /** A section confirmation must name a section that currently belongs to the confirmed course. */
    private void requireVisibleSection(UUID accountId, LearningViews.VisitRequest request) {
        if (request.sectionId() == null) {
            return;
        }
        LearningPorts.CourseRecordTitles port = titles.getIfAvailable();
        if (port == null) {
            throw new LearningFailure(503, "LEARNING_UNAVAILABLE", "Learning records are temporarily unavailable.");
        }
        var key = new LearningPorts.SectionKey(request.courseId(), request.sectionId());
        var resolved = port.readCurrentTitles(accountId, List.of(request.courseId()), List.of(key));
        if (!resolved.sections().containsKey(key)) {
            throw new LearningFailure(404, "SECTION_NOT_FOUND", "Section not found in this course.");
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
