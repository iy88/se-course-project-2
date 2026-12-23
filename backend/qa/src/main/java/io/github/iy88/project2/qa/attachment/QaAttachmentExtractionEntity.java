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
@Table(name = "qa_attachment_extraction", schema = "public")
public class QaAttachmentExtractionEntity {
    @Id
    private UUID id;

    @Column(name = "attachment_id")
    private UUID attachmentId;

    @Column(name = "original_checksum")
    private String originalChecksum;

    @Column(name = "extractor_version")
    private String extractorVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "extraction_status")
    private QaAttachmentExtractionState extractionStatus;

    private int attempt;

    @Column(name = "execution_epoch")
    private UUID executionEpoch;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "lease_heartbeat_at")
    private Instant leaseHeartbeatAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "failure_code")
    private String failureCode;

    private boolean retryable;

    @Column(name = "created_at")
    private Instant createdAt;

    protected QaAttachmentExtractionEntity() { }

    public QaAttachmentExtractionEntity(UUID id, UUID attachmentId, String originalChecksum,
            String extractorVersion, Instant now) {
        this.id = id;
        this.attachmentId = attachmentId;
        this.originalChecksum = originalChecksum;
        this.extractorVersion = extractorVersion;
        this.extractionStatus = QaAttachmentExtractionState.NOT_EXTRACTED;
        this.attempt = 0;
        this.createdAt = now;
    }

    public UUID id() {
        return id;
    }

    public UUID attachmentId() {
        return attachmentId;
    }

    public String originalChecksum() {
        return originalChecksum;
    }

    public String extractorVersion() {
        return extractorVersion;
    }

    public QaAttachmentExtractionState extractionStatus() {
        return extractionStatus;
    }

    public int attempt() {
        return attempt;
    }

    public UUID executionEpoch() {
        return executionEpoch;
    }

    public Instant startedAt() {
        return startedAt;
    }

    boolean leaseLiveAt(Instant staleBefore) {
        Instant renewedAt = leaseHeartbeatAt == null ? startedAt : leaseHeartbeatAt;
        return extractionStatus == QaAttachmentExtractionState.EXTRACTING
                && renewedAt != null && renewedAt.isAfter(staleBefore);
    }

    void renewLease(Instant now) {
        leaseHeartbeatAt = now;
    }

    public Instant completedAt() {
        return completedAt;
    }

    public String failureCode() {
        return failureCode;
    }

    public boolean retryable() {
        return retryable;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public boolean ready() {
        return extractionStatus == QaAttachmentExtractionState.READY;
    }

    public void claim(Instant now, UUID epoch) {
        extractionStatus = QaAttachmentExtractionState.EXTRACTING;
        attempt++;
        executionEpoch = epoch;
        startedAt = now;
        leaseHeartbeatAt = now;
        completedAt = null;
        failureCode = null;
        retryable = false;
    }

    public void ready(Instant now) {
        extractionStatus = QaAttachmentExtractionState.READY;
        completedAt = now;
        failureCode = null;
        retryable = false;
        executionEpoch = null;
    }

    public void failed(String code, boolean canRetry, Instant now) {
        extractionStatus = QaAttachmentExtractionState.FAILED;
        completedAt = now;
        failureCode = code;
        retryable = canRetry;
        executionEpoch = null;
    }
}
