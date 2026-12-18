package io.github.iy88.project2.material.version;

import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.kernel.MaterialFailure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "material_version", schema = "public")
public class MaterialVersionEntity {
    @Id
    private UUID id;

    @Column(name = "material_id")
    private UUID materialId;

    @Column(name = "version_no")
    private int versionNo;

    @Enumerated(EnumType.STRING)
    @Column(name = "version_status")
    private MaterialVersionStatus versionStatus;

    @Column(name = "version_note")
    private String versionNote;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    @Column(name = "effective_at")
    private Instant effectiveAt;

    @Column(name = "file_set_fingerprint")
    private String fileSetFingerprint;

    @Column(name = "index_input_digest")
    private String indexInputDigest;

    @Column(name = "joint_review_request_id")
    private UUID jointReviewRequestId;

    @Column(name = "withdrawn_at")
    private Instant withdrawnAt;

    @Column(name = "withdraw_reason")
    private String withdrawReason;

    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "row_version")
    private long rowVersion;

    protected MaterialVersionEntity() { }

    public MaterialVersionEntity(UUID id, UUID materialId, int versionNo, String versionNote, UUID createdBy,
            Instant now) {
        this.id = id;
        this.materialId = materialId;
        this.versionNo = versionNo;
        this.versionNote = versionNote;
        this.createdBy = createdBy;
        this.createdAt = now;
        this.versionStatus = MaterialVersionStatus.EDITING;
        this.rowVersion = 1;
    }

    public UUID id() {
        return id;
    }

    public UUID materialId() {
        return materialId;
    }

    public int versionNo() {
        return versionNo;
    }

    public MaterialVersionStatus status() {
        return versionStatus;
    }

    public String versionNote() {
        return versionNote;
    }

    public Instant submittedAt() {
        return submittedAt;
    }

    public Instant effectiveAt() {
        return effectiveAt;
    }

    public String fileSetFingerprint() {
        return fileSetFingerprint;
    }

    public UUID jointReviewRequestId() {
        return jointReviewRequestId;
    }

    public Instant withdrawnAt() {
        return withdrawnAt;
    }

    public String withdrawReason() {
        return withdrawReason;
    }

    public UUID createdBy() {
        return createdBy;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public long rowVersion() {
        return rowVersion;
    }

    public void submit(String fingerprint, Instant now) {
        versionStatus = MaterialVersionStatus.PENDING_REVIEW;
        fileSetFingerprint = fingerprint;
        submittedAt = now;
        rowVersion++;
    }

    /** Freezes this editing version into a joint course review request. */
    public void submitForJoint(String fingerprint, UUID reviewRequestId, Instant now) {
        versionStatus = MaterialVersionStatus.PENDING_REVIEW;
        fileSetFingerprint = fingerprint;
        submittedAt = now;
        jointReviewRequestId = reviewRequestId;
        rowVersion++;
    }

    public void clearJointReview() {
        jointReviewRequestId = null;
    }

    public String indexInputDigest() {
        return requireDigest(indexInputDigest);
    }

    public String indexInputDigestOrNull() {
        return indexInputDigest;
    }

    private static String requireDigest(String digest) {
        if (digest == null || digest.isBlank()) {
            throw MaterialFailure.conflict("MATERIAL_VERSION_UNFROZEN", "Missing frozen index input digest.");
        }
        return digest;
    }

    public void approve(String digest) {
        indexInputDigest = requireDigest(digest);
        versionStatus = MaterialVersionStatus.APPROVED_PENDING_PUBLICATION;
        rowVersion++;
    }

    public void publicationFailed() {
        versionStatus = MaterialVersionStatus.PUBLICATION_FAILED;
        rowVersion++;
    }

    public void publicationInvalidated() {
        versionStatus = MaterialVersionStatus.PUBLICATION_INVALIDATED;
        jointReviewRequestId = null;
        rowVersion++;
    }

    public void retryPublication() {
        versionStatus = MaterialVersionStatus.APPROVED_PENDING_PUBLICATION;
        rowVersion++;
    }

    public void activate(Instant now) {
        versionStatus = MaterialVersionStatus.AVAILABLE;
        effectiveAt = now;
        rowVersion++;
    }

    public void supersede() {
        versionStatus = MaterialVersionStatus.SUPERSEDED;
        rowVersion++;
    }

    public void reject() {
        versionStatus = MaterialVersionStatus.REJECTED;
        rowVersion++;
    }

    public void withdraw(String reason, Instant now) {
        versionStatus = MaterialVersionStatus.WITHDRAWN;
        withdrawReason = reason;
        withdrawnAt = now;
        rowVersion++;
    }

    public void offShelf(Instant now) {
        versionStatus = MaterialVersionStatus.OFF_SHELF;
        withdrawnAt = now;
        rowVersion++;
    }
}
