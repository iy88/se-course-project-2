package io.github.iy88.project2.qa.attachment;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "qa_attachment", schema = "public")
public class QaAttachmentEntity {
    @Id
    private UUID id;

    @Column(name = "session_id")
    private UUID sessionId;

    @Column(name = "object_id")
    private UUID objectId;

    private String filename;

    @Column(name = "media_type")
    private String mediaType;

    @Column(name = "size_bytes")
    private long sizeBytes;

    @Column(name = "stored_at")
    private Instant storedAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "object_missing_at")
    private Instant objectMissingAt;

    protected QaAttachmentEntity() { }

    public QaAttachmentEntity(UUID id, UUID sessionId, UUID objectId, String filename, String mediaType,
            long sizeBytes, Instant storedAt, Instant expiresAt) {
        this.id = id;
        this.sessionId = sessionId;
        this.objectId = objectId;
        this.filename = filename;
        this.mediaType = mediaType;
        this.sizeBytes = sizeBytes;
        this.storedAt = storedAt;
        this.expiresAt = expiresAt;
    }

    public UUID id() {
        return id;
    }

    public UUID sessionId() {
        return sessionId;
    }

    public UUID objectId() {
        return objectId;
    }

    public String filename() {
        return filename;
    }

    public String mediaType() {
        return mediaType;
    }

    public long sizeBytes() {
        return sizeBytes;
    }

    public Instant storedAt() {
        return storedAt;
    }

    public Instant expiresAt() {
        return expiresAt;
    }

    public Instant objectMissingAt() {
        return objectMissingAt;
    }

    public boolean availableAt(Instant now) {
        return objectMissingAt == null && expiresAt != null && expiresAt.isAfter(now);
    }

    public void markObjectMissing(Instant now) {
        if (objectMissingAt == null) {
            objectMissingAt = now;
        }
    }

    /** Revokes future access while preserving the database expiry invariant. */
    public void revokeAt(Instant now) {
        Instant at = now.isAfter(storedAt) ? now : storedAt.plusMillis(1);
        if (expiresAt == null || at.isBefore(expiresAt)) {
            expiresAt = at;
        }
    }
}
