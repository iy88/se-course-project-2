package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.course.LearningPorts;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** One confirmed course or section access. Clients confirm after the body is rendered. */
@Entity
@Table(name = "learning_visit", schema = "public")
public class LearningVisitEntity {

    @Id
    private UUID eventId;

    @Column(name = "account_id")
    private UUID accountId;

    @Column(name = "course_id")
    private UUID courseId;

    @Column(name = "content_id")
    private UUID contentId;

    @Column(name = "section_id")
    private UUID sectionId;

    @Column(name = "visit_id")
    private UUID visitId;

    @Column(name = "practice_title")
    private String practiceTitle;

    @Enumerated(EnumType.STRING)
    @Column(name = "actor_role")
    private LearningPorts.ActorRole actorRole;

    @Column(name = "counts_as_student")
    private boolean countsAsStudent;

    @Column(name = "occurred_at")
    private Instant occurredAt;

    protected LearningVisitEntity() {
    }

    public LearningVisitEntity(UUID eventId, UUID accountId, UUID courseId, UUID contentId, UUID sectionId,
            UUID visitId, LearningPorts.ActorRole actorRole, boolean countsAsStudent, Instant occurredAt) {
        this.eventId = eventId;
        this.accountId = accountId;
        this.courseId = courseId;
        this.contentId = contentId;
        this.sectionId = sectionId;
        this.visitId = visitId;
        this.actorRole = actorRole;
        this.countsAsStudent = countsAsStudent;
        this.occurredAt = occurredAt;
    }

    void markPractice(String title) {
        practiceTitle = java.util.Objects.requireNonNull(title);
    }

    boolean isReading() {
        return practiceTitle == null;
    }

    public UUID eventId() {
        return eventId;
    }

    public UUID accountId() {
        return accountId;
    }

    public UUID courseId() {
        return courseId;
    }

    public UUID contentId() {
        return contentId;
    }

    public UUID sectionId() {
        return sectionId;
    }

    public UUID visitId() {
        return visitId;
    }

    public LearningPorts.ActorRole actorRole() {
        return actorRole;
    }

    public boolean countsAsStudent() {
        return countsAsStudent;
    }

    public Instant occurredAt() {
        return occurredAt;
    }

    /** Replays are accepted only when the stored payload matches the confirmed visit exactly. */
    public boolean matches(UUID requestedCourseId, UUID requestedContentId, UUID requestedSectionId) {
        return isReading() && courseId.equals(requestedCourseId) && contentId.equals(requestedContentId)
                && java.util.Objects.equals(sectionId, requestedSectionId);
    }

}
