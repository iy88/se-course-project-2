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
