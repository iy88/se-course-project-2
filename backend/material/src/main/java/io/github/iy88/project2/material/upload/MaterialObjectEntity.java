package io.github.iy88.project2.material.upload;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "material_object", schema = "public")
public class MaterialObjectEntity {
    @Id
    private UUID id;

    @Column(name = "object_key")
    private String objectKey;

    @Column(name = "object_status")
    private String objectStatus;

    @Column(name = "media_type")
    private String mediaType;

    @Column(name = "size_bytes")
    private Long sizeBytes;

    private String checksum;

    @Column(name = "checksum_algorithm")
    private String checksumAlgorithm;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "staged_extraction_id")
    private UUID stagedExtractionId;

    @Column(name = "staging_epoch")
    private UUID stagingEpoch;

    @Column(name = "stage_expires_at")
    private Instant stageExpiresAt;

    protected MaterialObjectEntity() { }

    public MaterialObjectEntity(UUID id, String objectKey, String mediaType, Instant now) {
        this.id = id;
        this.objectKey = objectKey;
        this.mediaType = mediaType;
        this.createdAt = now;
        this.objectStatus = "ISSUED";
    }

    public UUID id() {
        return id;
    }

    public String objectKey() {
        return objectKey;
    }

    public String objectStatus() {
        return objectStatus;
    }

    public String mediaType() {
        return mediaType;
    }

    public Long sizeBytes() {
        return sizeBytes;
    }

    public String checksum() {
        return checksum;
    }

    public String checksumAlgorithm() {
        return checksumAlgorithm;
    }

    public UUID stagedExtractionId() {
        return stagedExtractionId;
    }

    public void stage(UUID extractionId, UUID epoch, Instant expiresAt) {
        if (!"ISSUED".equals(objectStatus)) {
            throw new IllegalStateException("Only a new object can be staged.");
        }
        stagedExtractionId = extractionId;
        stagingEpoch = epoch;
        stageExpiresAt = expiresAt;
        objectStatus = "STAGED";
    }

    public boolean stagedFor(UUID extractionId, UUID epoch) {
        return "STAGED".equals(objectStatus) && extractionId.equals(stagedExtractionId)
                && epoch.equals(stagingEpoch);
    }

    public boolean cleanupDue(Instant now) {
        return "CLEANUP_PENDING".equals(objectStatus) || "CLEANUP_CLAIMED".equals(objectStatus)
                || ("STAGED".equals(objectStatus) && !stageExpiresAt.isAfter(now));
    }

    public void claimCleanup() {
        objectStatus = "CLEANUP_CLAIMED";
    }

    public void confirm(long bytes, String digest, String algorithm, String contentType) {
        objectStatus = "CONFIRMED";
        sizeBytes = bytes;
        checksum = digest;
        checksumAlgorithm = algorithm;
        if (contentType != null && !contentType.isBlank()) {
            mediaType = contentType;
        }
    }

    public void cleanupPending() {
        objectStatus = "CLEANUP_PENDING";
    }

    public void deleted() {
        objectStatus = "DELETED";
    }
}
