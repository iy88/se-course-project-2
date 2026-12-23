package io.github.iy88.project2.qa.attachment;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "qa_attachment_object", schema = "public")
public class QaAttachmentObjectEntity {
    @Id
    private UUID id;

    @Column(name = "immutable_key")
    private String immutableKey;

    @Column(name = "media_type")
    private String mediaType;

    @Column(name = "size_bytes")
    private Long sizeBytes;

    private String checksum;

    @Enumerated(EnumType.STRING)
    @Column(name = "object_state")
    private QaAttachmentObjectState objectState;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "derived_execution_epoch")
    private UUID derivedExecutionEpoch;

    @Column(name = "derived_put_pending")
    private boolean derivedPutPending;

    @Column(name = "delete_retry_at")
    private Instant deleteRetryAt;

    protected QaAttachmentObjectEntity() { }

    public QaAttachmentObjectEntity(UUID id, String immutableKey, String mediaType, Instant now) {
        this.id = id;
        this.immutableKey = immutableKey;
        this.mediaType = mediaType;
        this.createdAt = now;
        this.objectState = QaAttachmentObjectState.ISSUED;
    }

    public UUID id() {
        return id;
    }

    public String immutableKey() {
        return immutableKey;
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

    public QaAttachmentObjectState objectState() {
        return objectState;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public boolean issued() {
        return objectState == QaAttachmentObjectState.ISSUED;
    }

    void stageDerived(UUID epoch) {
        derivedExecutionEpoch = epoch;
        objectState = QaAttachmentObjectState.STAGED;
    }

    boolean stagedFor(UUID epoch) {
        return objectState == QaAttachmentObjectState.STAGED && epoch.equals(derivedExecutionEpoch);
    }

    UUID derivedExecutionEpoch() {
        return derivedExecutionEpoch;
    }

    boolean derivedPutPending() {
        return derivedPutPending;
    }

    void startDerivedPut() {
        derivedPutPending = true;
    }

    void finishDerivedPut() {
        derivedPutPending = false;
        deleteRetryAt = null;
    }

    Instant deleteRetryAt() {
        return deleteRetryAt;
    }

    void claimCleanup() {
        objectState = QaAttachmentObjectState.CLEANUP_CLAIMED;
    }

    void retryDeleteAt(Instant when) {
        deleteRetryAt = when;
    }

    public void confirm(long bytes, String digest, String contentType) {
        objectState = QaAttachmentObjectState.CONFIRMED;
        sizeBytes = bytes;
        checksum = digest;
        if (contentType != null && !contentType.isBlank()) {
            mediaType = contentType;
        }
    }

    public void cleanupPending() {
        objectState = QaAttachmentObjectState.CLEANUP_PENDING;
    }

    public void deleted() {
        objectState = QaAttachmentObjectState.DELETED;
    }
}
