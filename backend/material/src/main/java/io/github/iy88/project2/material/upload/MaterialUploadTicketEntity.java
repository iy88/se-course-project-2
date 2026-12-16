package io.github.iy88.project2.material.upload;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "material_upload_ticket", schema = "public")
public class MaterialUploadTicketEntity {
    @Id
    private UUID id;

    @Column(name = "object_id")
    private UUID objectId;

    @Column(name = "issuer_id")
    private UUID issuerId;

    @Column(name = "scope_kind")
    private String scopeKind;

    @Column(name = "scope_id")
    private UUID scopeId;

    @Column(name = "request_id")
    private UUID requestId;

    @Column(name = "file_name")
    private String fileName;

    @Column(name = "declared_size")
    private long declaredSize;

    @Column(name = "media_type")
    private String mediaType;

    @Column(name = "declared_checksum")
    private String declaredChecksum;

    @Column(name = "checksum_algorithm")
    private String checksumAlgorithm;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "created_at")
    private Instant createdAt;

    protected MaterialUploadTicketEntity() { }

    public MaterialUploadTicketEntity(UUID id, UUID objectId, UUID issuerId, UUID versionId, UUID requestId,
            String fileName, long declaredSize, String mediaType, String checksumAlgorithm, String declaredChecksum,
            Instant expiresAt, Instant now) {
        this.id = id;
        this.objectId = objectId;
        this.issuerId = issuerId;
        this.scopeKind = "MATERIAL_VERSION";
        this.scopeId = versionId;
        this.requestId = requestId;
        this.fileName = fileName;
        this.declaredSize = declaredSize;
        this.mediaType = mediaType;
        this.checksumAlgorithm = checksumAlgorithm;
        this.declaredChecksum = declaredChecksum;
        this.expiresAt = expiresAt;
        this.createdAt = now;
    }

    public UUID id() {
        return id;
    }

    public UUID objectId() {
        return objectId;
    }

    public UUID issuerId() {
        return issuerId;
    }

    public String scopeKind() {
        return scopeKind;
    }

    public UUID scopeId() {
        return scopeId;
    }

    public UUID requestId() {
        return requestId;
    }

    public String fileName() {
        return fileName;
    }

    public long declaredSize() {
        return declaredSize;
    }

    public String mediaType() {
        return mediaType;
    }

    public String declaredChecksum() {
        return declaredChecksum;
    }

    public String checksumAlgorithm() {
        return checksumAlgorithm;
    }

    public Instant expiresAt() {
        return expiresAt;
    }

    public boolean expired(Instant now) {
        return !expiresAt.isAfter(now);
    }

    /** Extends the signature window when an idempotent retry reuses the same ticket. */
    public void renew(Instant newExpiry) {
        expiresAt = newExpiry;
    }
}
