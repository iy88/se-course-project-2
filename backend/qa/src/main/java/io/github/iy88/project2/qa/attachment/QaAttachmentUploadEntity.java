package io.github.iy88.project2.qa.attachment;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "qa_attachment_upload", schema = "public")
public class QaAttachmentUploadEntity {
    @Id
    private UUID id;

    @Column(name = "session_id")
    private UUID sessionId;

    @Column(name = "issuer_id")
    private UUID issuerId;

    @Column(name = "request_id")
    private UUID requestId;

    @Column(name = "object_id")
    private UUID objectId;

    @Column(name = "declared_size")
    private long declaredSize;

    private String filename;

    @Column(name = "media_type")
    private String mediaType;

    @Column(name = "checksum_algorithm")
    private String checksumAlgorithm;

    private String checksum;

    @Column(name = "spec_hash")
    private String specHash;

    @Column(name = "latest_signature_expiry")
    private Instant latestSignatureExpiry;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "confirmed_attachment_id")
    private UUID confirmedAttachmentId;

    protected QaAttachmentUploadEntity() { }

    public QaAttachmentUploadEntity(UUID id, UUID sessionId, UUID issuerId, UUID requestId, UUID objectId,
            long declaredSize, String filename, String mediaType, String checksumAlgorithm, String checksum,
            String specHash, Instant latestSignatureExpiry, Instant createdAt) {
        this.id = id;
        this.sessionId = sessionId;
        this.issuerId = issuerId;
        this.requestId = requestId;
        this.objectId = objectId;
        this.declaredSize = declaredSize;
        this.filename = filename;
        this.mediaType = mediaType;
        this.checksumAlgorithm = checksumAlgorithm;
        this.checksum = checksum;
        this.specHash = specHash;
        this.latestSignatureExpiry = latestSignatureExpiry;
        this.createdAt = createdAt;
    }

    public UUID id() {
        return id;
    }

    public UUID sessionId() {
        return sessionId;
    }

    public UUID issuerId() {
        return issuerId;
    }

    public UUID requestId() {
        return requestId;
    }

    public UUID objectId() {
        return objectId;
    }

    public long declaredSize() {
        return declaredSize;
    }

    public String filename() {
        return filename;
    }

    public String mediaType() {
        return mediaType;
    }

    public String checksumAlgorithm() {
        return checksumAlgorithm;
    }

    public String checksum() {
        return checksum;
    }

    public String specHash() {
        return specHash;
    }

    public Instant latestSignatureExpiry() {
        return latestSignatureExpiry;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public UUID confirmedAttachmentId() {
        return confirmedAttachmentId;
    }

    public void renew(Instant expiry) {
        latestSignatureExpiry = expiry;
    }

    public void confirm(UUID attachmentId) {
        confirmedAttachmentId = attachmentId;
    }
}
