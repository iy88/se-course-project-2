package io.github.iy88.project2.material.access;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "material_open_fact", schema = "public")
public class MaterialOpenFactEntity {
    @Id
    @Column(name = "event_id")
    private UUID eventId;

    @Column(name = "visit_id")
    private UUID visitId;

    @Column(name = "actor_id")
    private UUID actorId;

    @Column(name = "actor_role_snapshot")
    private String actorRoleSnapshot;

    @Column(name = "counts_as_student")
    private boolean countsAsStudent;

    @Column(name = "occurred_at")
    private Instant occurredAt;

    @Column(name = "material_id")
    private UUID materialId;

    @Column(name = "material_version_id")
    private UUID materialVersionId;

    @Column(name = "file_id")
    private UUID fileId;

    private String source;

    @Column(name = "course_id")
    private UUID courseId;

    @Column(name = "content_id")
    private UUID contentId;

    @Column(name = "section_id")
    private UUID sectionId;

    @Column(name = "reference_id")
    private UUID referenceId;

    @Column(name = "feed_seq")
    private long feedSeq;

    @Column(name = "target_digest")
    private String targetDigest;

    protected MaterialOpenFactEntity() { }

    public MaterialOpenFactEntity(UUID eventId, UUID visitId, UUID actorId, String actorRoleSnapshot,
            boolean countsAsStudent, Instant occurredAt, UUID materialId, UUID materialVersionId, UUID fileId,
            String source, UUID courseId, UUID contentId, UUID sectionId, long feedSeq, String targetDigest) {
        this(eventId, visitId, actorId, actorRoleSnapshot, countsAsStudent, occurredAt, materialId,
                materialVersionId, fileId, source, courseId, contentId, sectionId, feedSeq, targetDigest, null);
    }

    public MaterialOpenFactEntity(UUID eventId, UUID visitId, UUID actorId, String actorRoleSnapshot,
            boolean countsAsStudent, Instant occurredAt, UUID materialId, UUID materialVersionId, UUID fileId,
            String source, UUID courseId, UUID contentId, UUID sectionId, long feedSeq, String targetDigest,
            UUID referenceId) {
        this.referenceId = referenceId;
        this.eventId = eventId;
        this.visitId = visitId;
        this.actorId = actorId;
        this.actorRoleSnapshot = actorRoleSnapshot;
        this.countsAsStudent = countsAsStudent;
        this.occurredAt = occurredAt;
        this.materialId = materialId;
        this.materialVersionId = materialVersionId;
        this.fileId = fileId;
        this.source = source;
        this.courseId = courseId;
        this.contentId = contentId;
        this.sectionId = sectionId;
        this.feedSeq = feedSeq;
        this.targetDigest = targetDigest;
    }

    public UUID referenceId() {
        return referenceId;
    }

    public UUID eventId() {
        return eventId;
    }

    public UUID visitId() {
        return visitId;
    }

    public UUID actorId() {
        return actorId;
    }

    public String actorRoleSnapshot() {
        return actorRoleSnapshot;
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

    public boolean countsAsStudent() {
        return countsAsStudent;
    }

    public Instant occurredAt() {
        return occurredAt;
    }

    public UUID materialId() {
        return materialId;
    }

    public UUID materialVersionId() {
        return materialVersionId;
    }

    public UUID fileId() {
        return fileId;
    }

    public String source() {
        return source;
    }

    public String targetDigest() {
        return targetDigest;
    }

    public long feedSeq() {
        return feedSeq;
    }
}
