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

/**
 * Read model of material open facts. The material slice owns and commits the facts; this module
 * only projects them so learning aggregates never read another module's private tables.
 */
@Entity
@Table(name = "material_open_projection", schema = "public")
public class MaterialOpenEntity {

    @Id
    private UUID eventId;

    @Column(name = "visit_id")
    private UUID visitId;

    @Column(name = "account_id")
    private UUID accountId;

    @Enumerated(EnumType.STRING)
    @Column(name = "actor_role")
    private LearningPorts.ActorRole actorRole;

    @Column(name = "counts_as_student")
    private boolean countsAsStudent;

    @Column(name = "occurred_at")
    private Instant occurredAt;

    @Column(name = "material_id")
    private UUID materialId;

    @Column(name = "material_version_id")
    private UUID materialVersionId;

    @Column(name = "course_id")
    private UUID courseId;

    @Column(name = "content_id")
    private UUID contentId;

    @Column(name = "section_id")
    private UUID sectionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "source")
    private LearningPorts.MaterialSource source;

    protected MaterialOpenEntity() {
    }

    public MaterialOpenEntity(LearningPorts.MaterialOpen fact) {
        this.eventId = fact.eventId();
        this.visitId = fact.visitId();
        this.accountId = fact.actorId();
        this.actorRole = fact.actorRoleSnapshot();
        this.countsAsStudent = fact.countsAsStudent();
        this.occurredAt = fact.occurredAt();
        this.materialId = fact.materialId();
        this.materialVersionId = fact.materialVersionId();
        this.courseId = fact.courseId();
        this.contentId = fact.contentId();
        this.sectionId = fact.sectionId();
        this.source = fact.source();
    }

    public UUID eventId() {
        return eventId;
    }

    public UUID accountId() {
        return accountId;
    }

    public UUID materialId() {
        return materialId;
    }

    public UUID courseId() {
        return courseId;
    }

    public UUID sectionId() {
        return sectionId;
    }

    public Instant occurredAt() {
        return occurredAt;
    }

    public boolean countsAsStudent() {
        return countsAsStudent;
    }

    public LearningPorts.MaterialSource source() {
        return source;
    }
}
