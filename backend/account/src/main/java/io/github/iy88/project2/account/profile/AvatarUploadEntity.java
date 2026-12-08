package io.github.iy88.project2.account.profile;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "account_avatar_upload", schema = "public")
class AvatarUploadEntity {
    @Id
    private UUID id;

    @Column(name = "account_id")
    private UUID accountId;

    @Column(name = "request_id")
    private UUID requestId;

    @Column(name = "object_size")
    private int objectSize;

    @Column(name = "media_type")
    private String mediaType;

    private String sha256;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "bound_at")
    private Instant boundAt;

    protected AvatarUploadEntity() {}

    AvatarUploadEntity(UUID accountId, AvatarUploads.UploadRequest request, String checksum, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.accountId = accountId;
        this.requestId = request.requestId();
        this.objectSize = request.sizeBytes();
        this.mediaType = request.mediaType();
        this.sha256 = checksum;
        this.expiresAt = expiresAt;
    }

    UUID id() {
        return id;
    }

    int size() {
        return objectSize;
    }

    String mediaType() {
        return mediaType;
    }

    String sha256() {
        return sha256;
    }

    Instant expiresAt() {
        return expiresAt;
    }

    UUID receiptId() {
        return confirmedAt == null ? null : id;
    }

    boolean owns(UUID actor) {
        return accountId.equals(actor);
    }

    boolean matches(AvatarUploads.UploadRequest request, String checksum) {
        return objectSize == request.sizeBytes() && mediaType.equals(request.mediaType()) && sha256.equals(checksum);
    }

    boolean canBind(Instant now) {
        return confirmedAt != null && boundAt == null && expiresAt.isAfter(now);
    }

    void confirm(Instant now) {
        confirmedAt = now;
    }

    void bind(Instant now) {
        boundAt = now;
    }
}
