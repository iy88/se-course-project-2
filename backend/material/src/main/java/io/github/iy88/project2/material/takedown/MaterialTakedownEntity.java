package io.github.iy88.project2.material.takedown;

import io.github.iy88.project2.material.kernel.MaterialTakedownStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "material_takedown_request", schema = "public")
public class MaterialTakedownEntity {
    @Id
    private UUID id;

    @Column(name = "material_id")
    private UUID materialId;

    @Column(name = "target_version_id")
    private UUID targetVersionId;

    @Column(name = "requested_by")
    private UUID requestedBy;

    @Enumerated(EnumType.STRING)
    @Column(name = "takedown_status")
    private MaterialTakedownStatus takedownStatus;

    private String reason;

    @Column(name = "impact_fingerprint")
    private String impactFingerprint;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "impact_snapshot")
    private String impactSnapshot;

    @Column(name = "impact_confirmed_version_id")
    private UUID impactConfirmedVersionId;

    @Column(name = "impact_confirmed_at")
    private Instant impactConfirmedAt;

    @Column(name = "reviewer_id")
    private UUID reviewerId;

    @Column(name = "reviewer_role")
    private String reviewerRole;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decision_reason")
    private String decisionReason;

    @Column(name = "decided_version_id")
    private UUID decidedVersionId;

    @Column(name = "auto_withdrawn_version_id")
    private UUID autoWithdrawnVersionId;

    @Column(name = "created_at")
    private Instant createdAt;

    protected MaterialTakedownEntity() { }

    public MaterialTakedownEntity(UUID id, UUID materialId, UUID targetVersionId, UUID requestedBy, String reason,
            Instant now) {
        this.id = id;
        this.materialId = materialId;
        this.targetVersionId = targetVersionId;
        this.requestedBy = requestedBy;
        this.reason = reason;
        this.createdAt = now;
        this.takedownStatus = MaterialTakedownStatus.OPEN;
    }

    public UUID id() {
        return id;
    }

    public UUID materialId() {
        return materialId;
    }

    public UUID targetVersionId() {
        return targetVersionId;
    }

    public UUID requestedBy() {
        return requestedBy;
    }

    public MaterialTakedownStatus status() {
        return takedownStatus;
    }

    public String reason() {
        return reason;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public String impactFingerprint() {
        return impactFingerprint;
    }

    public String impactSnapshot() {
        return impactSnapshot;
    }

    public UUID impactConfirmedVersionId() {
        return impactConfirmedVersionId;
    }

    public Instant impactConfirmedAt() {
        return impactConfirmedAt;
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

    public String decisionReason() {
        return decisionReason;
    }

    public UUID decidedVersionId() {
        return decidedVersionId;
    }

    public UUID autoWithdrawnVersionId() {
        return autoWithdrawnVersionId;
    }

    public void rebindTarget(UUID versionId) {
        targetVersionId = versionId;
        impactFingerprint = null;
        impactSnapshot = null;
        impactConfirmedVersionId = null;
        impactConfirmedAt = null;
    }

    public void confirm(String fingerprint, String snapshot, Instant now) {
        this.impactFingerprint = fingerprint;
        this.impactSnapshot = snapshot;
        this.impactConfirmedVersionId = targetVersionId;
        this.impactConfirmedAt = now;
    }

    public void approve(UUID reviewer, String role, String decisionReason, UUID decidedVersionId,
            UUID autoWithdrawnVersionId, Instant now) {
        takedownStatus = MaterialTakedownStatus.APPROVED;
        reviewerId = reviewer;
        reviewerRole = role;
        this.decisionReason = decisionReason;
        this.decidedVersionId = decidedVersionId;
        this.autoWithdrawnVersionId = autoWithdrawnVersionId;
        decidedAt = now;
    }

    public void reject(UUID reviewer, String role, String decisionReason, Instant now) {
        takedownStatus = MaterialTakedownStatus.REJECTED;
        reviewerId = reviewer;
        reviewerRole = role;
        this.decisionReason = decisionReason;
        decidedAt = now;
    }

    public void withdraw(Instant now) {
        takedownStatus = MaterialTakedownStatus.WITHDRAWN;
        decidedAt = now;
    }
}
