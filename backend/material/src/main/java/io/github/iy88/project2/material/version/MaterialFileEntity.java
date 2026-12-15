package io.github.iy88.project2.material.version;

import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialUploadState;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "material_file", schema = "public")
public class MaterialFileEntity {
    @Id
    private UUID id;

    @Column(name = "version_id")
    private UUID versionId;

    @Column(name = "upload_id")
    private UUID uploadId;

    @Column(name = "object_id")
    private UUID objectId;

    @Column(name = "file_name")
    private String fileName;

    @Column(name = "media_type")
    private String mediaType;

    @Column(name = "size_bytes")
    private long sizeBytes;

    private String checksum;

    @Enumerated(EnumType.STRING)
    @Column(name = "upload_status")
    private MaterialUploadState uploadState;

    @Enumerated(EnumType.STRING)
    @Column(name = "extraction_status")
    private MaterialExtractionState extractionState;

    @Column(name = "created_at")
    private Instant createdAt;

    protected MaterialFileEntity() { }

    public MaterialFileEntity(UUID id, UUID versionId, UUID uploadId, String fileName, String mediaType,
            long sizeBytes, Instant now) {
        this.id = id;
        this.versionId = versionId;
        this.uploadId = uploadId;
        this.fileName = fileName;
        this.mediaType = mediaType;
        this.sizeBytes = sizeBytes;
        this.createdAt = now;
        this.uploadState = MaterialUploadState.ISSUED;
        this.extractionState = MaterialExtractionState.WAITING;
    }

    public UUID id() {
        return id;
    }

    public UUID versionId() {
        return versionId;
    }

    public UUID uploadId() {
        return uploadId;
    }

    public UUID objectId() {
        return objectId;
    }

    public String fileName() {
        return fileName;
    }

    public String mediaType() {
        return mediaType;
    }

    public long sizeBytes() {
        return sizeBytes;
    }

    public String checksum() {
        return checksum;
    }

    public MaterialUploadState uploadState() {
        return uploadState;
    }

    public MaterialExtractionState extractionState() {
        return extractionState;
    }

    public void confirm(UUID confirmedObjectId, long confirmedSize, String confirmedChecksum) {
        objectId = confirmedObjectId;
        sizeBytes = confirmedSize;
        checksum = confirmedChecksum;
        uploadState = MaterialUploadState.CONFIRMED;
        extractionState = MaterialExtractionState.WAITING;
    }

    public void replace() {
        uploadState = MaterialUploadState.REPLACED;
    }

    public void fail() {
        uploadState = MaterialUploadState.FAILED;
    }

    public void remove() {
        uploadState = MaterialUploadState.REMOVED;
    }

    public void extraction(MaterialExtractionState state) {
        extractionState = state;
    }
}
