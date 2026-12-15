package io.github.iy88.project2.material.review;

import io.github.iy88.project2.material.kernel.MaterialReviewDecision;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "material_review", schema = "public")
public class MaterialReviewEntity {
    @Id
    private UUID id;

    @Column(name = "version_id")
    private UUID versionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "review_decision")
    private MaterialReviewDecision decision;

    private String reason;

    @Column(name = "visible_reason_summary")
    private String visibleReasonSummary;

    @Column(name = "reviewer_id")
    private UUID reviewerId;

    @Column(name = "reviewer_role")
    private String reviewerRole;

    @Column(name = "decided_at")
    private Instant decidedAt;

    protected MaterialReviewEntity() { }

    public MaterialReviewEntity(UUID id, UUID versionId, MaterialReviewDecision decision, String reason,
            String visibleReasonSummary, UUID reviewerId, String reviewerRole, Instant now) {
        this.id = id;
        this.versionId = versionId;
        this.decision = decision;
        this.reason = reason;
        this.visibleReasonSummary = visibleReasonSummary;
        this.reviewerId = reviewerId;
        this.reviewerRole = reviewerRole;
        this.decidedAt = now;
    }

    public UUID id() {
        return id;
    }

    public UUID versionId() {
        return versionId;
    }

    public MaterialReviewDecision decision() {
        return decision;
    }

    public String reason() {
        return reason;
    }

    public String visibleReasonSummary() {
        return visibleReasonSummary;
    }

    public UUID reviewerId() {
        return reviewerId;
    }

    public String reviewerRole() {
        return reviewerRole;
    }

    public Instant decidedAt() {
        return decidedAt;
    }
}
