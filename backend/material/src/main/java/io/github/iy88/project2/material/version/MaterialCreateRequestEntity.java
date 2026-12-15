package io.github.iy88.project2.material.version;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** Idempotency record of one material creation request keyed by issuer and client request id. */
@Entity
@Table(name = "material_create_request", schema = "public")
@IdClass(MaterialCreateRequestKey.class)
public class MaterialCreateRequestEntity {
    @Id
    @Column(name = "issuer_id")
    private UUID issuerId;

    @Id
    @Column(name = "request_id")
    private UUID requestId;

    @Column(name = "request_digest")
    private String requestDigest;

    @Column(name = "material_id")
    private UUID materialId;

    @Column(name = "version_id")
    private UUID versionId;

    @Column(name = "created_at")
    private Instant createdAt;

    protected MaterialCreateRequestEntity() { }

    public MaterialCreateRequestEntity(UUID issuerId, UUID requestId, String requestDigest, UUID materialId,
            UUID versionId, Instant now) {
        this.issuerId = issuerId;
        this.requestId = requestId;
        this.requestDigest = requestDigest;
        this.materialId = materialId;
        this.versionId = versionId;
        this.createdAt = now;
    }

    public String requestDigest() {
        return requestDigest;
    }

    public UUID materialId() {
        return materialId;
    }

    public UUID versionId() {
        return versionId;
    }
}
